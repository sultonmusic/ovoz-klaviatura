package uz.sulton.ovoz;

import android.Manifest;
import android.animation.ValueAnimator;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.inputmethodservice.InputMethodService;
import android.os.Handler;
import android.os.Looper;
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
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * The keyboard: a voice panel (tap the microphone, speak, the words appear in
 * the text field as you talk) and a regular typing panel for O‘zbek (lotin and
 * кирилл), Тоҷикӣ, Русский and English. Recognition runs fully on the phone.
 */
public class KeyboardService extends InputMethodService implements Recognizer.Listener {

    static final String PREFS = "ovoz";
    static final String KEY_LANG = "lang";

    private static final int BG = 0xFF15171C;
    private static final int KEY = 0xFF2B2E36;
    private static final int KEY_DARK = 0xFF1F2228;
    private static final int TEXT = 0xFFF2F3F5;
    private static final int MUTED = 0xFF9AA0AA;
    private static final int ACCENT = 0xFF3D7BFF;
    private static final int RED = 0xFFE5484D;

    private enum Mode { VOICE, LETTERS, SYMBOLS }

    private final Handler ui = new Handler(Looper.getMainLooper());

    private Lang lang = Lang.UZ_LATN;
    private Mode mode = Mode.VOICE;
    private boolean shift;
    private boolean capsLock;
    private long lastShiftTap;

    private LinearLayout root;
    private LinearLayout chips;
    private TextView modeButton;
    private FrameLayout content;
    private LinearLayout bottomRow;
    private TextView status;
    private TextView preview;
    private MicButton micButton;

    /** Text inserted before the dictated words (a space when needed). */
    private String prefix = "";
    private boolean composing;
    private boolean busy; // finishing a session

    // ---- lifecycle -------------------------------------------------------

    @Override
    public void onCreate() {
        super.onCreate();
        lang = Lang.byName(prefs().getString(KEY_LANG, Lang.UZ_LATN.name()));
    }

    @Override
    public View onCreateInputView() {
        root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(BG);
        root.setPadding(dp(4), dp(4), dp(4), dp(6));

        // Top bar: languages + mode switch.
        LinearLayout top = new LinearLayout(this);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        HorizontalScrollView scroll = new HorizontalScrollView(this);
        scroll.setHorizontalScrollBarEnabled(false);
        chips = new LinearLayout(this);
        chips.setOrientation(LinearLayout.HORIZONTAL);
        scroll.addView(chips);
        top.addView(scroll, new LinearLayout.LayoutParams(0, dp(40), 1));
        modeButton = key("⌨", KEY_DARK, 20);
        modeButton.setOnClickListener(v -> {
            haptic(v);
            setMode(mode == Mode.VOICE ? Mode.LETTERS : Mode.VOICE);
        });
        top.addView(modeButton, new LinearLayout.LayoutParams(dp(52), dp(38)));
        root.addView(top);

        content = new FrameLayout(this);
        root.addView(content, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(212)));

        bottomRow = new LinearLayout(this);
        bottomRow.setOrientation(LinearLayout.HORIZONTAL);
        root.addView(bottomRow, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(50)));

        buildChips();
        setMode(mode);
        return root;
    }

    @Override
    public void onStartInputView(EditorInfo info, boolean restarting) {
        super.onStartInputView(info, restarting);
        shift = false;
        capsLock = false;
        int cls = info.inputType & EditorInfo.TYPE_MASK_CLASS;
        if (mode == Mode.SYMBOLS && cls != EditorInfo.TYPE_CLASS_NUMBER && cls != EditorInfo.TYPE_CLASS_PHONE) {
            mode = Mode.VOICE;
        }
        if (cls == EditorInfo.TYPE_CLASS_NUMBER || cls == EditorInfo.TYPE_CLASS_PHONE) {
            mode = Mode.SYMBOLS;
        }
        if (root != null) {
            setMode(mode);
        }
    }

    @Override
    public void onFinishInputView(boolean finishingInput) {
        if (Recognizer.get().isRunning()) {
            Recognizer.get().stop();
        }
        super.onFinishInputView(finishingInput);
    }

    @Override
    public void onDestroy() {
        Recognizer.get().cancel();
        super.onDestroy();
    }

    @Override
    public boolean onEvaluateFullscreenMode() {
        return false;
    }

    // ---- building the views -----------------------------------------------

    private void buildChips() {
        chips.removeAllViews();
        for (Lang l : Lang.values()) {
            TextView c = new TextView(this);
            c.setText(l.label);
            c.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
            c.setGravity(Gravity.CENTER);
            c.setPadding(dp(14), 0, dp(14), 0);
            boolean on = l == lang;
            c.setTextColor(on ? Color.WHITE : MUTED);
            c.setTypeface(Typeface.DEFAULT, on ? Typeface.BOLD : Typeface.NORMAL);
            c.setBackground(round(on ? ACCENT : KEY_DARK, dp(16)));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, dp(32));
            lp.setMargins(dp(3), 0, dp(3), 0);
            c.setOnClickListener(v -> {
                haptic(v);
                selectLang(l);
            });
            chips.addView(c, lp);
        }
    }

    private void selectLang(Lang l) {
        if (Recognizer.get().isRunning()) {
            Recognizer.get().stop();
        }
        lang = l;
        prefs().edit().putString(KEY_LANG, l.name()).apply();
        buildChips();
        setMode(mode);
    }

    private void setMode(Mode m) {
        mode = m;
        modeButton.setText(m == Mode.VOICE ? "⌨" : "🎤");
        content.removeAllViews();
        if (m == Mode.VOICE) {
            content.addView(voicePanel());
        } else {
            if (Recognizer.get().isRunning()) {
                Recognizer.get().stop();
            }
            content.addView(keysPanel(m == Mode.SYMBOLS ? Lang.SYMBOLS : lang.rows));
        }
        buildBottomRow();
    }

    private View voicePanel() {
        LinearLayout v = new LinearLayout(this);
        v.setOrientation(LinearLayout.VERTICAL);
        v.setGravity(Gravity.CENTER_HORIZONTAL);

        status = new TextView(this);
        status.setTextColor(MUTED);
        status.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        status.setGravity(Gravity.CENTER);
        v.addView(status, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(24)));

        preview = new TextView(this);
        preview.setTextColor(TEXT);
        preview.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        preview.setGravity(Gravity.CENTER);
        preview.setMaxLines(2);
        preview.setEllipsize(TextUtils.TruncateAt.START);
        preview.setPadding(dp(12), 0, dp(12), 0);
        v.addView(preview, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(50)));

        micButton = new MicButton(this);
        micButton.setOnClickListener(x -> {
            haptic(x);
            toggleMic();
        });
        v.addView(micButton, new LinearLayout.LayoutParams(dp(132), dp(132)));

        refreshVoiceUi();
        return v;
    }

    private View keysPanel(String[][] rows) {
        LinearLayout panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        int h = dp(212) / rows.length;
        for (String[] row : rows) {
            LinearLayout r = new LinearLayout(this);
            r.setOrientation(LinearLayout.HORIZONTAL);
            r.setGravity(Gravity.CENTER);
            int letters = 0;
            for (String k : row) {
                if (!k.equals("⇧") && !k.equals("⌫")) {
                    letters++;
                }
            }
            // Short rows are centred with the same key width as the widest row.
            int widest = 0;
            for (String[] rr : rows) {
                widest = Math.max(widest, rr.length);
            }
            float pad = row.length < widest && letters == row.length ? (widest - row.length) / 2f : 0;
            if (pad > 0) {
                r.addView(new View(this), new LinearLayout.LayoutParams(0, 1, pad));
            }
            for (String k : row) {
                r.addView(letterKey(k), keyParams(k.equals("⇧") || k.equals("⌫") ? 1.5f : 1f, h));
            }
            if (pad > 0) {
                r.addView(new View(this), new LinearLayout.LayoutParams(0, 1, pad));
            }
            panel.addView(r, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, h));
        }
        return panel;
    }

    private View letterKey(String k) {
        switch (k) {
            case "⌫":
                return backspaceKey();
            case "⇧": {
                TextView t = key(capsLock ? "⇪" : "⇧", shift ? ACCENT : KEY_DARK, 20);
                t.setOnClickListener(v -> {
                    haptic(v);
                    long now = System.currentTimeMillis();
                    if (shift && now - lastShiftTap < 350) {
                        capsLock = true;
                    } else if (shift) {
                        shift = false;
                        capsLock = false;
                    } else {
                        shift = true;
                    }
                    lastShiftTap = now;
                    setMode(mode);
                });
                return t;
            }
            default: {
                TextView t = key(mode == Mode.LETTERS && shift ? upper(k) : k, KEY, 20);
                t.setOnClickListener(v -> {
                    haptic(v);
                    String s = mode == Mode.LETTERS && shift ? upper(k) : k;
                    commit(s);
                    if (shift && !capsLock && mode == Mode.LETTERS) {
                        shift = false;
                        setMode(mode);
                    }
                });
                return t;
            }
        }
    }

    private void buildBottomRow() {
        bottomRow.removeAllViews();
        int h = dp(46);

        TextView globe = key("🌐", KEY_DARK, 18);
        globe.setOnClickListener(v -> {
            haptic(v);
            if (!switchToNextInputMethod(false)) {
                picker();
            }
        });
        globe.setOnLongClickListener(v -> {
            picker();
            return true;
        });
        bottomRow.addView(globe, keyParams(1.1f, h));

        TextView sym = key(mode == Mode.SYMBOLS ? "ABC" : "123", KEY_DARK, 15);
        sym.setOnClickListener(v -> {
            haptic(v);
            setMode(mode == Mode.SYMBOLS ? Mode.LETTERS : Mode.SYMBOLS);
        });
        bottomRow.addView(sym, keyParams(1.2f, h));

        TextView comma = key(",", KEY, 20);
        comma.setOnClickListener(v -> {
            haptic(v);
            commit(",");
        });
        bottomRow.addView(comma, keyParams(0.9f, h));

        TextView space = key(lang.label, KEY, 13);
        space.setTextColor(MUTED);
        space.setOnClickListener(v -> {
            haptic(v);
            commit(" ");
        });
        space.setOnLongClickListener(v -> {
            picker();
            return true;
        });
        bottomRow.addView(space, keyParams(3.6f, h));

        TextView dot = key(".", KEY, 20);
        dot.setOnClickListener(v -> {
            haptic(v);
            commit(".");
        });
        bottomRow.addView(dot, keyParams(0.9f, h));

        if (mode == Mode.VOICE) {
            bottomRow.addView(backspaceKey(), keyParams(1.3f, h));
        }

        TextView enter = key(enterLabel(), ACCENT, 18);
        enter.setOnClickListener(v -> {
            haptic(v);
            enter();
        });
        bottomRow.addView(enter, keyParams(1.4f, h));
    }

    private TextView backspaceKey() {
        TextView t = key("⌫", KEY_DARK, 20);
        final Runnable[] repeat = new Runnable[1];
        repeat[0] = () -> {
            deleteOne();
            ui.postDelayed(repeat[0], 60);
        };
        t.setOnTouchListener((v, e) -> {
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    haptic(v);
                    v.setPressed(true);
                    deleteOne();
                    ui.postDelayed(repeat[0], 450);
                    return true;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    v.setPressed(false);
                    ui.removeCallbacks(repeat[0]);
                    return true;
                default:
                    return true;
            }
        });
        return t;
    }

    // ---- actions ------------------------------------------------------------

    private void commit(String s) {
        InputConnection ic = getCurrentInputConnection();
        if (ic == null) {
            return;
        }
        if (composing) {
            ic.finishComposingText();
            composing = false;
        }
        ic.commitText(s, 1);
    }

    private void deleteOne() {
        InputConnection ic = getCurrentInputConnection();
        if (ic == null) {
            return;
        }
        CharSequence sel = ic.getSelectedText(0);
        if (sel != null && sel.length() > 0) {
            ic.commitText("", 1);
            return;
        }
        sendDownUpKeyEvents(KeyEvent.KEYCODE_DEL);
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
        int action = info == null ? EditorInfo.IME_ACTION_NONE
                : info.imeOptions & EditorInfo.IME_MASK_ACTION;
        boolean noAction = info == null
                || (info.imeOptions & EditorInfo.IME_FLAG_NO_ENTER_ACTION) != 0
                || action == EditorInfo.IME_ACTION_NONE
                || action == EditorInfo.IME_ACTION_UNSPECIFIED;
        if (noAction) {
            sendDownUpKeyEvents(KeyEvent.KEYCODE_ENTER);
        } else {
            ic.performEditorAction(action);
        }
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

    private void picker() {
        InputMethodManager imm = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
        if (imm != null) {
            imm.showInputMethodPicker();
        }
    }

    // ---- dictation ------------------------------------------------------------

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
            status.setText("Mikrofonga ruxsat kerak — ilova ochilmoqda…");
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
        preview.setText("");
        r.start(this, lang, this);
        refreshVoiceUi();
    }

    @Override
    public void onLoading() {
        if (status != null) {
            status.setText("Model tayyorlanmoqda… (birinchi marta bir necha soniya)");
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
        if (micButton != null) {
            micButton.setLevel(0);
        }
        refreshVoiceUi();
        if (status != null && text.isEmpty()) {
            status.setText("Hech narsa eshitilmadi — qaytadan urinib ko‘ring");
        }
    }

    @Override
    public void onError(String message) {
        busy = false;
        if (composing) {
            InputConnection ic = getCurrentInputConnection();
            if (ic != null) {
                ic.finishComposingText();
            }
            composing = false;
        }
        refreshVoiceUi();
        if (status != null) {
            status.setText("Xato: " + message);
        }
    }

    private void refreshVoiceUi() {
        if (status == null || micButton == null) {
            return;
        }
        boolean on = Recognizer.get().isRunning();
        micButton.setActive(on);
        if (on) {
            status.setText("Gapiring… (" + lang.label + ") — to‘xtatish uchun bosing");
        } else if (busy) {
            status.setText("Yakunlanmoqda…");
        } else {
            status.setText("Mikrofonni bosing va gapiring — " + lang.label);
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

    // ---- small helpers ---------------------------------------------------------

    private SharedPreferences prefs() {
        return getSharedPreferences(PREFS, MODE_PRIVATE);
    }

    private TextView key(String label, int color, int sp) {
        TextView t = new TextView(this);
        t.setText(label);
        t.setTextColor(TEXT);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        t.setGravity(Gravity.CENTER);
        t.setSingleLine(true);
        t.setBackground(round(color, dp(8)));
        t.setClickable(true);
        return t;
    }

    private LinearLayout.LayoutParams keyParams(float weight, int height) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, height, weight);
        lp.setMargins(dp(2), dp(3), dp(2), dp(3));
        return lp;
    }

    private static GradientDrawable round(int color, int radius) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(radius);
        return d;
    }

    private static String upper(String s) {
        if (s.equals("oʻ")) {
            return "Oʻ";
        }
        if (s.equals("gʻ")) {
            return "Gʻ";
        }
        if (s.length() == 2 && s.equals("sh")) {
            return "Sh";
        }
        if (s.equals("ch")) {
            return "Ch";
        }
        return s.toUpperCase(java.util.Locale.ROOT);
    }

    private void haptic(View v) {
        v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
    }

    private int dp(float v) {
        return Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v,
                getResources().getDisplayMetrics()));
    }

    /** The round microphone button; its ring follows the voice level. */
    static final class MicButton extends View {
        private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint ring = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint icon = new Paint(Paint.ANTI_ALIAS_FLAG);
        private boolean active;
        private float level;
        private float shown;
        private ValueAnimator anim;

        MicButton(Context c) {
            super(c);
            setClickable(true);
            icon.setColor(Color.WHITE);
            icon.setStyle(Paint.Style.STROKE);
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
        protected void onDraw(Canvas c) {
            float cx = getWidth() / 2f;
            float cy = getHeight() / 2f;
            float base = Math.min(cx, cy) * 0.55f;
            if (active) {
                ring.setColor(RED);
                ring.setAlpha(70);
                c.drawCircle(cx, cy, base * (1.1f + 0.7f * shown), ring);
                ring.setAlpha(40);
                c.drawCircle(cx, cy, base * (1.2f + 0.8f * shown), ring);
            }
            fill.setColor(active ? RED : ACCENT);
            c.drawCircle(cx, cy, base, fill);

            // Microphone glyph.
            float w = base * 0.13f;
            icon.setStrokeWidth(w);
            float mw = base * 0.22f;
            float top = cy - base * 0.42f;
            float bottom = cy + base * 0.08f;
            icon.setStyle(Paint.Style.FILL);
            c.drawRoundRect(cx - mw, top, cx + mw, bottom, mw, mw, icon);
            icon.setStyle(Paint.Style.STROKE);
            float aw = base * 0.36f;
            c.drawArc(cx - aw, cy - base * 0.25f, cx + aw, cy + base * 0.25f, 0, 180, false, icon);
            c.drawLine(cx, cy + base * 0.25f, cx, cy + base * 0.42f, icon);
            c.drawLine(cx - base * 0.18f, cy + base * 0.42f, cx + base * 0.18f, cy + base * 0.42f, icon);
        }
    }
}
