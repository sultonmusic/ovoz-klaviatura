package uz.sulton.ovoz;

import android.Manifest;
import android.animation.ValueAnimator;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.inputmethodservice.InputMethodService;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputConnection;
import android.view.inputmethod.InputMethodManager;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * Ovoz Klaviatura: a typing keyboard with word suggestions on top, and a
 * voice panel (speak — the words appear in the text field as you talk).
 * Languages: O‘zbek (lotin, кирилл), Тоҷикӣ, Русский, English.
 */
public class KeyboardService extends InputMethodService implements Recognizer.Listener {

    static final String PREFS = "ovoz";
    static final String KEY_LANG = "lang";

    private static final int ROW_DP = 54;
    private static final int STRIP_DP = 46;

    private enum Mode { LETTERS, SYMBOLS, VOICE, LANGS }

    private final Handler ui = new Handler(Looper.getMainLooper());
    private final Runnable refreshTask = this::refreshSuggestions;

    private Theme t;
    private Lang lang = Lang.UZ_LATN;
    private Mode mode = Mode.LETTERS;
    private boolean shift;
    private boolean capsLock;
    private long lastShiftTap;
    private boolean autoSpace;   // the last thing typed was a space we added after a word
    private long lastSpaceAt;

    private FrameLayout root;
    private LinearLayout strip;
    private FrameLayout panel;
    private LinearLayout bottom;
    private TextView bubble;
    private final TextView[] slots = new TextView[3];
    private final List<KeyView> letterKeys = new ArrayList<>();
    private KeyView shiftKey;

    private TextView status;
    private TextView preview;
    private MicButton micButton;

    private String prefix = "";
    private boolean composing;
    private boolean busy;

    // ---- lifecycle -------------------------------------------------------------

    @Override
    public void onCreate() {
        super.onCreate();
        lang = Lang.byName(prefs().getString(KEY_LANG, Lang.UZ_LATN.name()));
        Predictor.get(this, lang, null); // start loading the word list early
    }

    @Override
    public View onCreateInputView() {
        t = Theme.of(this);
        root = new FrameLayout(this);
        root.setBackgroundColor(t.bg);

        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(dp(3), 0, dp(3), dp(4));
        root.addView(col, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));

        strip = new LinearLayout(this);
        strip.setOrientation(LinearLayout.HORIZONTAL);
        strip.setGravity(Gravity.CENTER_VERTICAL);
        col.addView(strip, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(STRIP_DP)));

        panel = new FrameLayout(this);
        col.addView(panel, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(ROW_DP * 3)));

        bottom = new LinearLayout(this);
        bottom.setOrientation(LinearLayout.HORIZONTAL);
        col.addView(bottom, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(ROW_DP)));

        bubble = new TextView(this);
        bubble.setGravity(Gravity.CENTER);
        bubble.setTextColor(t.text);
        bubble.setTextSize(TypedValue.COMPLEX_UNIT_SP, 28);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(t.bubble);
        bg.setCornerRadius(dp(10));
        bubble.setBackground(bg);
        bubble.setElevation(dp(6));
        bubble.setVisibility(View.GONE);
        root.addView(bubble, new FrameLayout.LayoutParams(dp(52), dp(64)));

        setMode(mode);
        return root;
    }

    @Override
    public void onStartInputView(EditorInfo info, boolean restarting) {
        super.onStartInputView(info, restarting);
        capsLock = false;
        autoSpace = false;
        int cls = info.inputType & EditorInfo.TYPE_MASK_CLASS;
        boolean numeric = cls == EditorInfo.TYPE_CLASS_NUMBER || cls == EditorInfo.TYPE_CLASS_PHONE
                || cls == EditorInfo.TYPE_CLASS_DATETIME;
        if (numeric) {
            mode = Mode.SYMBOLS;
        } else if (mode == Mode.SYMBOLS || mode == Mode.LANGS) {
            mode = Mode.LETTERS;
        }
        if (root != null) {
            setMode(mode);
        }
        autoCaps();
        refreshSuggestions();
    }

    @Override
    public void onFinishInputView(boolean finishingInput) {
        if (Recognizer.get().isRunning()) {
            Recognizer.get().stop();
        }
        hideBubble();
        new Thread(Predictor::saveAll, "ovoz-save").start();
        super.onFinishInputView(finishingInput);
    }

    @Override
    public void onDestroy() {
        Recognizer.get().cancel();
        Predictor.saveAll();
        super.onDestroy();
    }

    @Override
    public boolean onEvaluateFullscreenMode() {
        return false;
    }

    @Override
    public void onUpdateSelection(int oldSelStart, int oldSelEnd, int newSelStart, int newSelEnd,
                                  int candidatesStart, int candidatesEnd) {
        super.onUpdateSelection(oldSelStart, oldSelEnd, newSelStart, newSelEnd, candidatesStart, candidatesEnd);
        if (!composing) {
            ui.removeCallbacks(refreshTask);
            ui.postDelayed(refreshTask, 30);
        }
    }

    // ---- modes and building ---------------------------------------------------

    private void setMode(Mode m) {
        if (m != Mode.VOICE && Recognizer.get().isRunning()) {
            Recognizer.get().stop();
        }
        mode = m;
        hideBubble();
        panel.removeAllViews();
        letterKeys.clear();
        shiftKey = null;
        status = null;
        preview = null;
        micButton = null;
        switch (m) {
            case VOICE:
                panel.addView(voicePanel());
                break;
            case LANGS:
                panel.addView(langPanel());
                break;
            case SYMBOLS:
                panel.addView(keysPanel(Lang.SYMBOLS));
                break;
            default:
                panel.addView(keysPanel(lang.rows));
                break;
        }
        buildStrip();
        buildBottom();
        refreshSuggestions();
    }

    private void buildStrip() {
        strip.removeAllViews();
        if (mode == Mode.VOICE) {
            TextView back = round("⌨", t.special, t.text, 20);
            back.setOnClickListener(v -> {
                haptic(v);
                setMode(Mode.LETTERS);
            });
            strip.addView(back, fixed(40, 36));
            status = new TextView(this);
            status.setTextColor(t.hint);
            status.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
            status.setGravity(Gravity.CENTER);
            status.setSingleLine(true);
            status.setEllipsize(TextUtils.TruncateAt.END);
            strip.addView(status, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1));
        } else {
            TextView mic = round("🎤", t.special, t.text, 17);
            mic.setOnClickListener(v -> {
                haptic(v);
                setMode(Mode.VOICE);
                toggleMic();
            });
            strip.addView(mic, fixed(40, 36));
            for (int i = 0; i < 3; i++) {
                if (i > 0) {
                    View d = new View(this);
                    d.setBackgroundColor(t.divider);
                    LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(1), dp(22));
                    strip.addView(d, lp);
                }
                TextView s = new TextView(this);
                s.setGravity(Gravity.CENTER);
                s.setTextColor(t.text);
                s.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17);
                s.setSingleLine(true);
                s.setEllipsize(TextUtils.TruncateAt.END);
                s.setPadding(dp(4), 0, dp(4), 0);
                if (i == 1) {
                    s.setTypeface(Typeface.DEFAULT_BOLD);
                }
                s.setBackground(pressable());
                s.setOnClickListener(v -> {
                    CharSequence w = ((TextView) v).getText();
                    if (w != null && w.length() > 0) {
                        haptic(v);
                        pick(w.toString());
                    }
                });
                slots[i] = s;
                strip.addView(s, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1));
            }
        }
        TextView pill = round(lang.shortName, mode == Mode.LANGS ? t.accent : t.special,
                mode == Mode.LANGS ? t.onAccent : t.text, 13);
        pill.setTypeface(Typeface.DEFAULT_BOLD);
        pill.setOnClickListener(v -> {
            haptic(v);
            setMode(mode == Mode.LANGS ? Mode.LETTERS : Mode.LANGS);
        });
        strip.addView(pill, fixed(46, 30));
    }

    private View keysPanel(String[][] rows) {
        LinearLayout p = new LinearLayout(this);
        p.setOrientation(LinearLayout.VERTICAL);
        int widest = 0;
        for (String[] r : rows) {
            widest = Math.max(widest, r.length);
        }
        for (String[] row : rows) {
            LinearLayout r = new LinearLayout(this);
            r.setOrientation(LinearLayout.HORIZONTAL);
            boolean hasSpecial = false;
            for (String k : row) {
                hasSpecial |= k.equals("⇧") || k.equals("⌫");
            }
            float side = !hasSpecial && row.length < widest ? (widest - row.length) / 2f : 0;
            if (side > 0) {
                r.addView(new View(this), new LinearLayout.LayoutParams(0, 1, side));
            }
            for (String k : row) {
                KeyView kv = makeKey(k);
                float w = 1f;
                if (k.equals("⇧") || k.equals("⌫")) {
                    w = hasSpecial ? Math.max(1.3f, (widest - (row.length - 2)) / 2f) : 1.3f;
                }
                r.addView(kv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, w));
            }
            if (side > 0) {
                r.addView(new View(this), new LinearLayout.LayoutParams(0, 1, side));
            }
            p.addView(r, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(ROW_DP)));
        }
        updateLetterLabels();
        return p;
    }

    private KeyView makeKey(String k) {
        KeyView kv;
        switch (k) {
            case "⇧":
                kv = new KeyView(this, t, k, "⇧", null, KeyView.Style.SPECIAL, 20);
                shiftKey = kv;
                break;
            case "⌫":
                kv = new KeyView(this, t, k, "⌫", null, KeyView.Style.SPECIAL, 20);
                break;
            default:
                kv = new KeyView(this, t, k, k, altFor(k), KeyView.Style.LETTER, 22);
                if (mode == Mode.LETTERS) {
                    letterKeys.add(kv);
                }
                break;
        }
        kv.setOnTouchListener(new KeyTouch(kv));
        return kv;
    }

    private void buildBottom() {
        bottom.removeAllViews();
        addBottom(new KeyView(this, t, "123", mode == Mode.SYMBOLS ? "ABC" : "?123", null, KeyView.Style.SPECIAL, 14), 1.4f);
        addBottom(new KeyView(this, t, "🌐", "🌐", null, KeyView.Style.SPECIAL, 17), 1f);
        addBottom(new KeyView(this, t, ",", ",", "!", KeyView.Style.LETTER, 20), 1f);
        KeyView space = new KeyView(this, t, "space", lang.label, null, KeyView.Style.LETTER, 13);
        addBottom(space, 4f);
        addBottom(new KeyView(this, t, ".", ".", "?", KeyView.Style.LETTER, 20), 1f);
        if (mode == Mode.VOICE || mode == Mode.LANGS) {
            addBottom(new KeyView(this, t, "⌫", "⌫", null, KeyView.Style.SPECIAL, 18), 1.3f);
        }
        addBottom(new KeyView(this, t, "↵", enterLabel(), null, KeyView.Style.ACCENT, 18), 1.6f);
    }

    private void addBottom(KeyView kv, float weight) {
        kv.setOnTouchListener(new KeyTouch(kv));
        bottom.addView(kv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, weight));
    }

    private View langPanel() {
        LinearLayout p = new LinearLayout(this);
        p.setOrientation(LinearLayout.VERTICAL);
        p.setPadding(dp(4), dp(6), dp(4), 0);
        Lang[] all = Lang.values();
        int n = all.length + 1;
        for (int row = 0; row < (n + 1) / 2; row++) {
            LinearLayout r = new LinearLayout(this);
            r.setOrientation(LinearLayout.HORIZONTAL);
            for (int c = 0; c < 2; c++) {
                int i = row * 2 + c;
                KeyView kv;
                if (i < all.length) {
                    final Lang l = all[i];
                    kv = new KeyView(this, t, "lang", l.label, l.shortName,
                            l == lang ? KeyView.Style.ACCENT : KeyView.Style.LETTER, 16);
                    kv.setOnClickListener(v -> {
                        haptic(v);
                        selectLang(l);
                        setMode(Mode.LETTERS);
                    });
                } else if (i == all.length) {
                    kv = new KeyView(this, t, "other", "Boshqa klaviatura", null, KeyView.Style.SPECIAL, 15);
                    kv.setOnClickListener(v -> {
                        haptic(v);
                        picker();
                    });
                } else {
                    r.addView(new View(this), new LinearLayout.LayoutParams(0, 1, 1));
                    continue;
                }
                r.addView(kv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1));
            }
            p.addView(r, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(50)));
        }
        return p;
    }

    private View voicePanel() {
        FrameLayout f = new FrameLayout(this);
        LinearLayout v = new LinearLayout(this);
        v.setOrientation(LinearLayout.VERTICAL);
        v.setGravity(Gravity.CENTER_HORIZONTAL);

        preview = new TextView(this);
        preview.setTextColor(t.text);
        preview.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17);
        preview.setGravity(Gravity.CENTER);
        preview.setMaxLines(2);
        preview.setEllipsize(TextUtils.TruncateAt.START);
        preview.setPadding(dp(16), dp(4), dp(16), 0);
        v.addView(preview, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(52)));

        micButton = new MicButton(this, t);
        micButton.setOnClickListener(x -> {
            haptic(x);
            toggleMic();
        });
        v.addView(micButton, new LinearLayout.LayoutParams(dp(108), dp(108)));
        f.addView(v);
        refreshVoiceUi();
        return f;
    }

    // ---- keys --------------------------------------------------------------------

    /** Press feedback, the letter bubble, long-press extras and backspace repeat. */
    private final class KeyTouch implements View.OnTouchListener {
        private final KeyView k;
        private boolean longFired;
        private final Runnable longPress = new Runnable() {
            @Override
            public void run() {
                onLong();
            }
        };
        private final Runnable repeat = new Runnable() {
            @Override
            public void run() {
                deleteOne();
                ui.postDelayed(this, 55);
            }
        };

        KeyTouch(KeyView k) {
            this.k = k;
        }

        @Override
        public boolean onTouch(View v, MotionEvent e) {
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    longFired = false;
                    k.setPressed(true);
                    haptic(k);
                    if (k.id.equals("⌫")) {
                        deleteOne();
                        ui.postDelayed(repeat, 420);
                        return true;
                    }
                    if (isCharKey(k.id)) {
                        showBubble(k, k.text());
                    }
                    ui.postDelayed(longPress, 380);
                    return true;
                case MotionEvent.ACTION_UP:
                    k.setPressed(false);
                    ui.removeCallbacks(longPress);
                    ui.removeCallbacks(repeat);
                    hideBubble();
                    if (k.id.equals("⌫")) {
                        return true;
                    }
                    if (longFired) {
                        String alt = longAlt(k);
                        if (alt != null) {
                            typeText(alt);
                        }
                    } else {
                        onKey(k);
                    }
                    return true;
                case MotionEvent.ACTION_CANCEL:
                    k.setPressed(false);
                    ui.removeCallbacks(longPress);
                    ui.removeCallbacks(repeat);
                    hideBubble();
                    return true;
                default:
                    return true;
            }
        }

        private void onLong() {
            switch (k.id) {
                case "space":
                case "🌐":
                    longFired = true;
                    k.setPressed(false);
                    picker();
                    return;
                default:
                    String alt = longAlt(k);
                    if (alt != null) {
                        longFired = true;
                        k.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
                        showBubble(k, alt);
                    }
            }
        }
    }

    private boolean isCharKey(String id) {
        return id.length() <= 2 && !id.equals("⇧") && !id.equals("⌫") && !id.equals("↵")
                && !id.equals("🌐");
    }

    private String altFor(String k) {
        return mode == Mode.SYMBOLS ? Lang.SYMBOL_ALTS.get(k) : lang.alts.get(k);
    }

    private String longAlt(KeyView k) {
        switch (k.id) {
            case ",":
                return "!";
            case ".":
                return "?";
            case "space":
            case "🌐":
            case "123":
            case "↵":
            case "⇧":
                return null;
            default:
                String a = altFor(k.id);
                if (a == null) {
                    return null;
                }
                return mode == Mode.LETTERS && shift && Character.isLetter(a.charAt(0)) ? upper(a) : a;
        }
    }

    private void onKey(KeyView k) {
        switch (k.id) {
            case "⇧": {
                long now = SystemClock.uptimeMillis();
                if (shift && !capsLock && now - lastShiftTap < 350) {
                    capsLock = true;
                } else if (shift || capsLock) {
                    shift = false;
                    capsLock = false;
                } else {
                    shift = true;
                }
                lastShiftTap = now;
                updateLetterLabels();
                refreshSuggestions();
                return;
            }
            case "123":
                setMode(mode == Mode.SYMBOLS ? Mode.LETTERS : Mode.SYMBOLS);
                return;
            case "🌐":
                selectLang(lang.next());
                if (mode != Mode.LETTERS && mode != Mode.VOICE) {
                    setMode(Mode.LETTERS);
                }
                return;
            case "space":
                space();
                return;
            case "↵":
                enter();
                return;
            default:
                typeText(k.text());
        }
    }

    private void typeText(String s) {
        InputConnection ic = getCurrentInputConnection();
        if (ic == null) {
            return;
        }
        finishComposing(ic);
        boolean punct = s.length() == 1 && ".,!?:;".indexOf(s.charAt(0)) >= 0;
        if (punct) {
            learnCurrentWord(ic);
            if (autoSpace) {
                CharSequence b = ic.getTextBeforeCursor(1, 0);
                if (b != null && b.length() == 1 && b.charAt(0) == ' ') {
                    ic.deleteSurroundingText(1, 0);
                }
                ic.commitText(s + " ", 1);
                autoSpace = true;
            } else {
                ic.commitText(s, 1);
            }
        } else {
            ic.commitText(s, 1);
            autoSpace = false;
            if (mode == Mode.LETTERS && shift && !capsLock) {
                shift = false;
                updateLetterLabels();
            }
        }
        if (punct) {
            autoCaps();
        }
        refreshSoon();
    }

    private void space() {
        InputConnection ic = getCurrentInputConnection();
        if (ic == null) {
            return;
        }
        finishComposing(ic);
        long now = SystemClock.uptimeMillis();
        CharSequence b = ic.getTextBeforeCursor(2, 0);
        if (now - lastSpaceAt < 450 && b != null && b.length() == 2 && b.charAt(1) == ' '
                && Character.isLetterOrDigit(b.charAt(0))) {
            ic.deleteSurroundingText(1, 0);
            ic.commitText(". ", 1);
            lastSpaceAt = 0;
            autoSpace = true;
        } else {
            learnCurrentWord(ic);
            ic.commitText(" ", 1);
            lastSpaceAt = now;
            autoSpace = false;
        }
        autoCaps();
        refreshSoon();
    }

    private void deleteOne() {
        InputConnection ic = getCurrentInputConnection();
        if (ic == null) {
            return;
        }
        finishComposing(ic);
        autoSpace = false;
        CharSequence sel = ic.getSelectedText(0);
        if (sel != null && sel.length() > 0) {
            ic.commitText("", 1);
        } else {
            CharSequence b = ic.getTextBeforeCursor(2, 0);
            // do not split a surrogate pair (emoji)
            if (b != null && b.length() == 2 && Character.isSurrogatePair(b.charAt(0), b.charAt(1))) {
                ic.deleteSurroundingText(2, 0);
            } else {
                sendDownUpKeyEvents(KeyEvent.KEYCODE_DEL);
            }
        }
        refreshSoon();
    }

    private void enter() {
        EditorInfo info = getCurrentInputEditorInfo();
        InputConnection ic = getCurrentInputConnection();
        if (ic == null) {
            return;
        }
        if (Recognizer.get().isRunning()) {
            Recognizer.get().stop();
        }
        finishComposing(ic);
        learnCurrentWord(ic);
        autoSpace = false;
        int action = info == null ? EditorInfo.IME_ACTION_NONE : info.imeOptions & EditorInfo.IME_MASK_ACTION;
        boolean noAction = info == null
                || (info.imeOptions & EditorInfo.IME_FLAG_NO_ENTER_ACTION) != 0
                || action == EditorInfo.IME_ACTION_NONE
                || action == EditorInfo.IME_ACTION_UNSPECIFIED;
        if (noAction) {
            sendDownUpKeyEvents(KeyEvent.KEYCODE_ENTER);
        } else {
            ic.performEditorAction(action);
        }
        autoCaps();
        refreshSoon();
    }

    private String enterLabel() {
        EditorInfo info = getCurrentInputEditorInfo();
        if (info == null || (info.imeOptions & EditorInfo.IME_FLAG_NO_ENTER_ACTION) != 0) {
            return "↵";
        }
        switch (info.imeOptions & EditorInfo.IME_MASK_ACTION) {
            case EditorInfo.IME_ACTION_GO:
                return "➜";
            case EditorInfo.IME_ACTION_SEARCH:
                return "🔍";
            case EditorInfo.IME_ACTION_SEND:
                return "➤";
            case EditorInfo.IME_ACTION_NEXT:
                return "⇥";
            case EditorInfo.IME_ACTION_DONE:
                return "✓";
            default:
                return "↵";
        }
    }

    private void selectLang(Lang l) {
        if (Recognizer.get().isRunning()) {
            Recognizer.get().stop();
        }
        lang = l;
        prefs().edit().putString(KEY_LANG, l.name()).apply();
        setMode(mode == Mode.LANGS ? Mode.LETTERS : mode);
    }

    private void picker() {
        InputMethodManager imm = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
        if (imm != null) {
            imm.showInputMethodPicker();
        }
    }

    private void updateLetterLabels() {
        for (KeyView k : letterKeys) {
            k.setText(shift ? upper(k.id) : k.id);
            String a = lang.alts.get(k.id);
            if (a != null) {
                k.setHint(shift && Character.isLetter(a.charAt(0)) ? upper(a) : a);
            }
        }
        if (shiftKey != null) {
            shiftKey.setText(capsLock ? "⇪" : "⇧");
            shiftKey.setActive(shift || capsLock);
        }
    }

    /** Turns shift on at the start of a sentence, where the field asks for it. */
    private void autoCaps() {
        if (capsLock || mode != Mode.LETTERS) {
            return;
        }
        InputConnection ic = getCurrentInputConnection();
        EditorInfo info = getCurrentInputEditorInfo();
        boolean want = false;
        if (ic != null && info != null && info.inputType != 0) {
            want = ic.getCursorCapsMode(info.inputType) != 0;
        }
        if (want != shift) {
            shift = want;
            updateLetterLabels();
        }
    }

    // ---- suggestions ------------------------------------------------------------

    private static final class Ctx {
        String word = "";
        String prev;
    }

    private Ctx context(InputConnection ic) {
        Ctx c = new Ctx();
        CharSequence b = ic == null ? null : ic.getTextBeforeCursor(80, 0);
        if (b == null) {
            return c;
        }
        int i = b.length();
        while (i > 0 && Predictor.isWordChar(b.charAt(i - 1))) {
            i--;
        }
        c.word = b.subSequence(i, b.length()).toString();
        int j = i;
        while (j > 0 && b.charAt(j - 1) == ' ') {
            j--;
        }
        if (j == 0) {
            c.prev = b.length() < 80 ? Predictor.START : null;
            return c;
        }
        char ch = b.charAt(j - 1);
        if (ch == '.' || ch == '!' || ch == '?' || ch == '\n') {
            c.prev = Predictor.START;
        } else if (Predictor.isWordChar(ch)) {
            int k = j;
            while (k > 0 && Predictor.isWordChar(b.charAt(k - 1))) {
                k--;
            }
            c.prev = b.subSequence(k, j).toString();
        }
        return c;
    }

    private void refreshSoon() {
        ui.removeCallbacks(refreshTask);
        ui.post(refreshTask);
    }

    private void refreshSuggestions() {
        if (slots[0] == null || mode == Mode.VOICE || mode == Mode.LANGS || strip == null) {
            return;
        }
        List<String> s = Collections.emptyList();
        EditorInfo info = getCurrentInputEditorInfo();
        boolean noSuggest = info == null || isPasswordish(info);
        Predictor p = noSuggest ? null : Predictor.get(this, lang, this::refreshSuggestions);
        if (p != null) {
            Ctx c = context(getCurrentInputConnection());
            if (!c.word.isEmpty()) {
                s = p.complete(c.word, c.prev, 3);
            } else {
                s = p.predict(c.prev, shift || Predictor.START.equals(c.prev) && wantsCaps(), 3);
            }
        }
        // best in the middle, then left, then right
        int[] order = {1, 0, 2};
        for (int i = 0; i < 3; i++) {
            TextView slot = slots[order[i]];
            if (slot != null) {
                slot.setText(i < s.size() ? s.get(i) : "");
            }
        }
    }

    private boolean wantsCaps() {
        EditorInfo info = getCurrentInputEditorInfo();
        return info != null && (info.inputType & EditorInfo.TYPE_TEXT_FLAG_CAP_SENTENCES) != 0;
    }

    private static boolean isPasswordish(EditorInfo info) {
        int cls = info.inputType & EditorInfo.TYPE_MASK_CLASS;
        int var = info.inputType & EditorInfo.TYPE_MASK_VARIATION;
        if (cls != EditorInfo.TYPE_CLASS_TEXT) {
            return cls != 0;
        }
        return var == EditorInfo.TYPE_TEXT_VARIATION_PASSWORD
                || var == EditorInfo.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
                || var == EditorInfo.TYPE_TEXT_VARIATION_WEB_PASSWORD
                || var == EditorInfo.TYPE_TEXT_VARIATION_EMAIL_ADDRESS
                || var == EditorInfo.TYPE_TEXT_VARIATION_URI
                || (info.inputType & EditorInfo.TYPE_TEXT_FLAG_NO_SUGGESTIONS) != 0;
    }

    private void pick(String word) {
        InputConnection ic = getCurrentInputConnection();
        if (ic == null) {
            return;
        }
        finishComposing(ic);
        Ctx c = context(ic);
        ic.beginBatchEdit();
        if (!c.word.isEmpty()) {
            ic.deleteSurroundingText(c.word.length(), 0);
        } else {
            CharSequence b = ic.getTextBeforeCursor(1, 0);
            if (b != null && b.length() == 1 && !Character.isWhitespace(b.charAt(0))) {
                word = " " + word;
            }
        }
        ic.commitText(word + " ", 1);
        ic.endBatchEdit();
        Predictor p = Predictor.get(this, lang, null);
        if (p != null && !isPasswordish(getCurrentInputEditorInfo())) {
            p.learn(c.prev, word.trim());
        }
        autoSpace = true;
        if (shift && !capsLock) {
            shift = false;
            updateLetterLabels();
        }
        autoCaps();
        refreshSoon();
    }

    private void learnCurrentWord(InputConnection ic) {
        EditorInfo info = getCurrentInputEditorInfo();
        if (info == null || isPasswordish(info)) {
            return;
        }
        Ctx c = context(ic);
        if (c.word.isEmpty()) {
            return;
        }
        Predictor p = Predictor.get(this, lang, null);
        if (p != null) {
            p.learn(c.prev, c.word);
        }
    }

    // ---- letter bubble -------------------------------------------------------------

    private final int[] tmp = new int[2];

    private void showBubble(View key, String s) {
        if (bubble == null || root == null) {
            return;
        }
        bubble.setText(s);
        root.getLocationInWindow(tmp);
        int rx = tmp[0];
        int ry = tmp[1];
        key.getLocationInWindow(tmp);
        int w = Math.max(dp(52), (int) (key.getWidth() * 1.25f));
        int h = dp(64);
        FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) bubble.getLayoutParams();
        lp.width = w;
        lp.height = h;
        lp.leftMargin = Math.max(0, Math.min(root.getWidth() - w, tmp[0] - rx + key.getWidth() / 2 - w / 2));
        lp.topMargin = Math.max(0, tmp[1] - ry - h + dp(8));
        bubble.setLayoutParams(lp);
        bubble.setVisibility(View.VISIBLE);
    }

    private void hideBubble() {
        if (bubble != null) {
            bubble.setVisibility(View.GONE);
        }
    }

    // ---- dictation -------------------------------------------------------------------

    private void toggleMic() {
        Recognizer r = Recognizer.get();
        if (r.isRunning()) {
            r.stop();
            busy = true;
            refreshVoiceUi();
            return;
        }
        if (busy) {
            return;
        }
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            if (status != null) {
                status.setText("Mikrofonga ruxsat kerak");
            }
            Intent i = new Intent(this, MainActivity.class);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            i.putExtra(MainActivity.EXTRA_ASK_MIC, true);
            startActivity(i);
            return;
        }
        InputConnection ic = getCurrentInputConnection();
        prefix = "";
        if (ic != null) {
            CharSequence before = ic.getTextBeforeCursor(1, 0);
            if (before != null && before.length() > 0 && !Character.isWhitespace(before.charAt(0))) {
                prefix = " ";
            }
        }
        if (preview != null) {
            preview.setText("");
        }
        r.start(this, lang, this);
        refreshVoiceUi();
    }

    @Override
    public void onLoading() {
        if (status != null) {
            status.setText("Model tayyorlanmoqda…");
        }
    }

    @Override
    public void onListening() {
        refreshVoiceUi();
    }

    @Override
    public void onText(String committed, String partial) {
        String text = join(committed, partial);
        if (preview != null) {
            preview.setText(text);
        }
        InputConnection ic = getCurrentInputConnection();
        if (ic != null && !text.isEmpty()) {
            ic.setComposingText(prefix + text, 1);
            composing = true;
        }
    }

    @Override
    public void onLevel(float level) {
        if (micButton != null) {
            micButton.setLevel(level);
        }
    }

    @Override
    public void onFinal(String text) {
        busy = false;
        InputConnection ic = getCurrentInputConnection();
        if (ic != null) {
            if (!text.isEmpty()) {
                ic.setComposingText(prefix + text, 1);
            }
            if (composing || !text.isEmpty()) {
                ic.finishComposingText();
            }
        }
        composing = false;
        if (!text.isEmpty()) {
            Predictor p = Predictor.get(this, lang, null);
            if (p != null) {
                p.learnText(text);
            }
        }
        if (micButton != null) {
            micButton.setLevel(0);
        }
        refreshVoiceUi();
        if (status != null && text.isEmpty()) {
            status.setText("Hech narsa eshitilmadi — yana urinib ko‘ring");
        }
    }

    @Override
    public void onError(String message) {
        busy = false;
        InputConnection ic = getCurrentInputConnection();
        if (ic != null) {
            finishComposing(ic);
        }
        refreshVoiceUi();
        if (status != null) {
            status.setText("Xato: " + message);
        }
    }

    private void finishComposing(InputConnection ic) {
        if (composing) {
            ic.finishComposingText();
            composing = false;
        }
    }

    private void refreshVoiceUi() {
        if (status == null || micButton == null) {
            return;
        }
        boolean on = Recognizer.get().isRunning();
        micButton.setActive(on);
        if (on) {
            status.setText("Gapiring… · " + lang.label);
            status.setTextColor(t.text);
        } else if (busy) {
            status.setText("Yakunlanmoqda…");
            status.setTextColor(t.hint);
        } else {
            status.setText("Mikrofonni bosing · " + lang.label);
            status.setTextColor(t.hint);
        }
    }

    private static String join(String a, String b) {
        if (a.isEmpty()) {
            return b;
        }
        if (b.isEmpty()) {
            return a;
        }
        return a + " " + b;
    }

    // ---- small helpers -----------------------------------------------------------------

    private SharedPreferences prefs() {
        return getSharedPreferences(PREFS, MODE_PRIVATE);
    }

    private TextView round(String label, int color, int fg, int sp) {
        TextView v = new TextView(this);
        v.setText(label);
        v.setTextColor(fg);
        v.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        v.setGravity(Gravity.CENTER);
        v.setSingleLine(true);
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(dp(18));
        v.setBackground(d);
        return v;
    }

    private LinearLayout.LayoutParams fixed(int wDp, int hDp) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(wDp), dp(hDp));
        lp.setMargins(dp(4), 0, dp(4), 0);
        return lp;
    }

    private android.graphics.drawable.Drawable pressable() {
        TypedValue tv = new TypedValue();
        getTheme().resolveAttribute(android.R.attr.selectableItemBackground, tv, true);
        return tv.resourceId != 0 ? getDrawable(tv.resourceId) : null;
    }

    private static String upper(String s) {
        if (s.length() == 2 && Character.isLetter(s.charAt(0)) && !Character.isLetter(s.charAt(1))) {
            return s.substring(0, 1).toUpperCase(Locale.ROOT) + s.substring(1); // oʻ → Oʻ
        }
        if (s.equals("sh") || s.equals("ch") || s.equals("ng")) {
            return s.substring(0, 1).toUpperCase(Locale.ROOT) + s.substring(1);
        }
        return s.toUpperCase(Locale.ROOT);
    }

    private void haptic(View v) {
        v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
    }

    private int dp(float v) {
        return Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v,
                getResources().getDisplayMetrics()));
    }

    /** The round microphone button; its rings follow the voice level. */
    static final class MicButton extends View {
        private final Theme t;
        private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint ring = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint icon = new Paint(Paint.ANTI_ALIAS_FLAG);
        private boolean active;
        private float level;
        private float shown;
        private ValueAnimator anim;

        MicButton(Context c, Theme t) {
            super(c);
            this.t = t;
            setClickable(true);
            icon.setStrokeCap(Paint.Cap.ROUND);
        }

        void setActive(boolean on) {
            active = on;
            if (on && anim == null) {
                anim = ValueAnimator.ofFloat(0, 1);
                anim.setDuration(1000);
                anim.setRepeatCount(ValueAnimator.INFINITE);
                anim.addUpdateListener(a -> {
                    shown += (level - shown) * 0.25f;
                    invalidate();
                });
                anim.start();
            } else if (!on && anim != null) {
                anim.cancel();
                anim = null;
                shown = 0;
            }
            invalidate();
        }

        void setLevel(float l) {
            level = l;
        }

        @Override
        protected void onDetachedFromWindow() {
            super.onDetachedFromWindow();
            if (anim != null) {
                anim.cancel();
                anim = null;
            }
        }

        @Override
        protected void onDraw(Canvas c) {
            float cx = getWidth() / 2f;
            float cy = getHeight() / 2f;
            float base = Math.min(cx, cy) * 0.62f;
            int col = active ? t.red : t.accent;
            if (active) {
                ring.setColor(col);
                ring.setAlpha(60);
                c.drawCircle(cx, cy, base * (1.08f + 0.45f * shown), ring);
                ring.setAlpha(30);
                c.drawCircle(cx, cy, base * (1.16f + 0.55f * shown), ring);
            }
            fill.setColor(col);
            c.drawCircle(cx, cy, base, fill);

            icon.setColor(active ? 0xFFFFFFFF : t.onAccent);
            float w = base * 0.12f;
            icon.setStrokeWidth(w);
            float mw = base * 0.2f;
            icon.setStyle(Paint.Style.FILL);
            c.drawRoundRect(cx - mw, cy - base * 0.45f, cx + mw, cy + base * 0.08f, mw, mw, icon);
            icon.setStyle(Paint.Style.STROKE);
            float aw = base * 0.34f;
            c.drawArc(cx - aw, cy - base * 0.24f, cx + aw, cy + base * 0.24f, 0, 180, false, icon);
            c.drawLine(cx, cy + base * 0.24f, cx, cy + base * 0.42f, icon);
            c.drawLine(cx - base * 0.17f, cy + base * 0.42f, cx + base * 0.17f, cy + base * 0.42f, icon);
        }
    }
}
