package uz.sulton.ovoz;

import android.Manifest;
import android.animation.ValueAnimator;
import android.content.ClipData;
import android.content.ClipDescription;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.inputmethodservice.InputMethodService;
import android.net.Uri;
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
import android.view.inputmethod.InputContentInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Ovoz Klaviatura, laid out like Gboard: a top bar with the tools button on the
 * left, word suggestions (or a fresh copy / screenshot to paste) in the middle
 * and the microphone on the right; letters; and ?123 · ☺, · 🌐 · space · . · enter.
 */
public class KeyboardService extends InputMethodService implements Recognizer.Listener {

    static final String PREFS = "ovoz";
    static final String KEY_LANG = "lang";
    static final String KEY_AUTOFIX = "autofix";
    private static final String KEY_TR = "translate_to"; // "" = no translation

    private static final int STRIP_DP = 48;
    private static final long FRESH_MS = 90_000;

    private enum Mode { LETTERS, SYMBOLS, VOICE, LANGS, TOOLS, CLIPBOARD, SHOTS, EMOJI, SAVED }

    private static final String[] EMOJI = (
            "😀 😂 🤣 😊 😍 🥰 😘 😎 🤔 😅 😭 😢 😡 🥺 😴 🤗 🙏 👍 👎 👏 🙌 💪 🤝 👋 ✌️ 👌 ❤️ 🧡 💛 💚 "
                    + "💙 💜 🖤 🤍 💔 💯 🔥 ✨ 🎉 🎁 🌹 🌸 ☀️ 🌙 ⭐ ⚡ ☔ ❄️ 🍎 🍉 🍕 🍔 ☕ 🍵 🍰 🎂 ⚽ 🏆 🎵 🎶 "
                    + "📱 💻 📷 🎧 🚗 ✈️ 🏠 🕌 📍 ⏰ 📌 ✅ ❌ ❓ ❗ 💬 👀 🙈 😇 🤩 😜 😏 😬 🤐 🥳 😱 🤯 🤤 😋 🥶")
            .split(" ");

    private final Handler ui = new Handler(Looper.getMainLooper());
    private final Runnable refreshTask = this::refreshStrip;
    private final Runnable flashEnd = () -> {
        flashText = null;
        refreshStrip();
    };

    private Theme t;
    private Lang lang = Lang.UZ_LATN;
    private Mode mode = Mode.LETTERS;
    private boolean shift;
    private boolean capsLock;
    private long lastShiftTap;
    private boolean autoSpace;
    private long lastSpaceAt;
    private String translateTo = "";
    private Clips clips;
    private Saved saved;
    private String flashText;

    private FrameLayout root;
    private LinearLayout strip;
    private LinearLayout center;
    private FrameLayout panel;
    private LinearLayout bottom;
    private TextView bubble;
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
        translateTo = prefs().getString(KEY_TR, "");
        Predictor.get(this, lang, null);
        clips = new Clips(this, this::refreshSoon);
        clips.start();
        saved = new Saved(this);
        Codes.listener = this::onCodeArrived;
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
        col.addView(panel, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(rowDp() * 3)));

        bottom = new LinearLayout(this);
        bottom.setOrientation(LinearLayout.HORIZONTAL);
        col.addView(bottom, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(rowDp())));

        bubble = new TextView(this);
        bubble.setGravity(Gravity.CENTER);
        bubble.setTextColor(t.text);
        bubble.setTextSize(TypedValue.COMPLEX_UNIT_SP, 28);
        bubble.setBackground(roundBg(t.bubble, dp(10)));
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
        trActive = false;
        trBuf.setLength(0);
        trResultText = "";
        int cls = info.inputType & EditorInfo.TYPE_MASK_CLASS;
        boolean numeric = cls == EditorInfo.TYPE_CLASS_NUMBER || cls == EditorInfo.TYPE_CLASS_PHONE
                || cls == EditorInfo.TYPE_CLASS_DATETIME;
        numericField = numeric;
        sym2 = false;
        if (numeric) {
            mode = Mode.SYMBOLS;
        } else {
            mode = Mode.LETTERS; // always the letter keys when the keyboard opens (mic runs on them too)
        }
        if (root != null) {
            setMode(mode);
        }
        autoCaps();
        if (clips != null) {
            clips.refresh(); // a screenshot just taken shows up on the strip by itself
        }
        Updater.autoCheck(this, this::refreshSoon); // a newer build is fetched on Wi-Fi, by itself
        applyNavBar();
        if (Codes.fresh() != null && looksLikeCodeField(info) && !isSecretField(info)) {
            insertCode(); // a verification code is waiting and this is the field for it
        }
        refreshStrip();
    }

    // ---- SMS verification codes ------------------------------------------------------

    /** A number field, or one whose hint/label talks about a code. Phone-number fields are left alone. */
    private boolean looksLikeCodeField(EditorInfo info) {
        if (info == null) {
            return false;
        }
        int cls = info.inputType & EditorInfo.TYPE_MASK_CLASS;
        if (cls == EditorInfo.TYPE_CLASS_NUMBER) {
            return true;
        }
        String hint = ((info.hintText == null ? "" : info.hintText.toString()) + " "
                + (info.label == null ? "" : info.label.toString())).toLowerCase(java.util.Locale.ROOT);
        return hint.contains("kod") || hint.contains("code") || hint.contains("otp") || hint.contains("sms")
                || hint.contains("tasdiq") || hint.contains("код") || hint.contains("смс") || hint.contains("pin");
    }

    /** A real password box (not just any number field). */
    private static boolean isSecretField(EditorInfo info) {
        if (info == null) {
            return true;
        }
        int cls = info.inputType & EditorInfo.TYPE_MASK_CLASS;
        int var = info.inputType & EditorInfo.TYPE_MASK_VARIATION;
        if (cls == EditorInfo.TYPE_CLASS_NUMBER) {
            return var == EditorInfo.TYPE_NUMBER_VARIATION_PASSWORD;
        }
        return cls == EditorInfo.TYPE_CLASS_TEXT && (var == EditorInfo.TYPE_TEXT_VARIATION_PASSWORD
                || var == EditorInfo.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
                || var == EditorInfo.TYPE_TEXT_VARIATION_WEB_PASSWORD);
    }

    private boolean insertCode() {
        String code = Codes.fresh();
        InputConnection ic = getCurrentInputConnection();
        if (code == null || ic == null) {
            return false;
        }
        ic.commitText(code, 1);
        Codes.markUsed();
        return true;
    }

    /** A code came in by SMS: put it in at once if the open field wants one, else offer it on the strip. */
    private void onCodeArrived() {
        EditorInfo info = getCurrentInputEditorInfo();
        if (isInputViewShown() && looksLikeCodeField(info) && !isSecretField(info) && insertCode()) {
            return;
        }
        refreshSoon();
    }

    /** Cleans the usual recognizer slips (see Predictor.cleanAsr); Latin Uzbek only, with autocorrect on. */
    private String fixDictation(String s) {
        if (lang != Lang.UZ_LATN || s == null || s.isEmpty() || !autoFixOn()) {
            return s;
        }
        Predictor p = Predictor.get(this, lang, null);
        return p == null ? s : p.cleanAsr(s);
    }

    private View updateChip() {
        LinearLayout chip = chipBase();
        ImageView ic = new ImageView(this);
        ic.setImageDrawable(Icons.drawable("save", t.accent));
        chip.addView(ic, new LinearLayout.LayoutParams(dp(22), dp(22)));
        TextView tv = label("Yangi versiya tayyor — o‘rnatish", 14, t.text);
        tv.setPadding(dp(8), 0, dp(4), 0);
        chip.addView(tv, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT));
        chip.setOnClickListener(v -> {
            haptic(v);
            new Thread(() -> {
                String msg;
                try {
                    msg = Updater.install(this) ? "O‘rnatish oynasi ochiladi…" : "Ruxsat bering, so‘ng yana bosing";
                } catch (Exception e) {
                    msg = "O‘rnatib bo‘lmadi";
                }
                final String m = msg;
                ui.post(() -> flash(m));
            }, "ovoz-install").start();
        });
        return chip;
    }

    private View codeChip(String code) {
        LinearLayout chip = chipBase();
        // only the code itself, no words
        TextView tv = label(code, 20, t.text);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        tv.setLetterSpacing(0.12f);
        tv.setPadding(dp(10), 0, dp(6), 0);
        chip.addView(tv, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT));
        chip.setOnClickListener(v -> {
            haptic(v);
            insertCode();
            refreshSoon();
        });
        return chip;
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
        if (clips != null) {
            clips.stop();
        }
        Codes.listener = null;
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

    // ---- modes -------------------------------------------------------------------

    private void setMode(Mode m) {
        if (m != Mode.VOICE && Recognizer.get().isRunning()) {
            Recognizer.get().stop();
        }
        mode = m;
        if (m != Mode.LETTERS && m != Mode.SYMBOLS) {
            trActive = false; // the translate window lives only on the letter / symbol keys
        }
        hideBubble();
        // the functions panel takes the whole keyboard (no bottom key row): three roomy rows of tiles
        boolean tools = m == Mode.TOOLS || m == Mode.LANGS || m == Mode.CLIPBOARD || m == Mode.SAVED
                || m == Mode.SHOTS || m == Mode.EMOJI;
        if (m != Mode.CLIPBOARD) {
            picking = false;
            picked.clear();
        }
        if (m != Mode.LANGS) {
            addingLang = false;
        }
        bottom.setVisibility(tools ? View.GONE : View.VISIBLE);
        ViewGroup.LayoutParams plp = panel.getLayoutParams();
        int ph = dp(rowDp() * (tools ? 4 : 3) + (trActive && !tools ? 76 : 0));
        if (plp != null && plp.height != ph) {
            plp.height = ph;
            panel.setLayoutParams(plp);
        }
        ViewGroup.LayoutParams blp = bottom.getLayoutParams();
        if (blp != null && blp.height != dp(rowDp())) {
            blp.height = dp(rowDp());
            bottom.setLayoutParams(blp);
        }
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
            case TOOLS:
                panel.addView(toolsPanel());
                break;
            case CLIPBOARD:
                panel.addView(clipboardPanel());
                break;
            case SAVED:
                panel.addView(savedPanel());
                break;
            case SHOTS:
                panel.addView(shotsPanel());
                break;
            case EMOJI:
                panel.addView(emojiPanel());
                break;
            case SYMBOLS:
                panel.addView(trWrap(keysPanel(sym2 ? Lang.SYMBOLS2 : Lang.SYMBOLS)));
                break;
            default:
                panel.addView(trWrap(keysPanel(lang.rows)));
                break;
        }
        buildStrip();
        buildBottom();
        refreshStrip();
    }

    private boolean typing() {
        return mode == Mode.LETTERS || mode == Mode.SYMBOLS;
    }

    // ---- top bar -------------------------------------------------------------------

    private void buildStrip() {
        strip.removeAllViews();
        boolean toolsOpen = mode != Mode.LETTERS && mode != Mode.SYMBOLS && mode != Mode.VOICE;
        View left = circle(trActive ? "@back" : mode == Mode.VOICE ? "@keyboard" : (toolsOpen ? "@close" : "@grid"), 20, false);
        left.setOnClickListener(v -> {
            haptic(v);
            if (trActive) {
                exitTranslate();
                return;
            }
            setMode(typing() ? Mode.TOOLS : Mode.LETTERS);
        });
        if (mode == Mode.TOOLS && left.getBackground() instanceof GradientDrawable) {
            ((GradientDrawable) left.getBackground()).setColor(t.closeBg);
        }
        strip.addView(left, square(42));

        center = new LinearLayout(this);
        center.setOrientation(LinearLayout.HORIZONTAL);
        center.setGravity(Gravity.CENTER);
        strip.addView(center, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1));

        View mic = circle(trActive ? "@done" : "@mic", 18,
                mode == Mode.VOICE || trActive || Recognizer.get().isRunning() || busy);
        mic.setOnClickListener(v -> {
            haptic(v);
            if (trActive) {
                trCommit(); // put the translation into the field
                return;
            }
            toggleMic();
        });
        strip.addView(mic, square(42));
    }

    private void refreshSoon() {
        ui.removeCallbacks(refreshTask);
        ui.post(refreshTask);
    }

    /** Fills the middle of the top bar: a message, a paste chip, or word suggestions. */
    private void refreshStrip() {
        if (center == null) {
            return;
        }
        center.removeAllViews();
        if (mode == Mode.VOICE) {
            status = label("", 14, t.hint);
            center.addView(status, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT));
            refreshVoiceUi();
            return;
        }
        if (flashText != null) {
            center.addView(label(flashText, 14, t.text), new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            return;
        }
        if (trActive && typing()) {
            addTrChips();
            return;
        }
        if (mode == Mode.TOOLS) {
            addToolbar(); // in place of the "Funksiyalar" title: icon buttons, translate among them
            return;
        }
        if (!typing()) {
            String title = mode == Mode.TOOLS ? "Funksiyalar" : mode == Mode.CLIPBOARD ? "Bufer"
                    : mode == Mode.SHOTS ? "Skrinshotlar" : mode == Mode.EMOJI ? "Emoji"
                    : mode == Mode.SAVED ? "Saqlanganlar" : "Tillar";
            TextView tv = label(title, 15, t.text);
            tv.setTypeface(Typeface.DEFAULT_BOLD);
            center.addView(tv, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT));
            return;
        }
        if (typing() && !trActive && (Recognizer.get().isRunning() || busy)) {
            // dictating: the words run across the top bar like a tape, newest on the right
            status = label("", 16, t.text);
            status.setGravity(Gravity.CENTER_VERTICAL | Gravity.END);
            status.setEllipsize(TextUtils.TruncateAt.START);
            center.addView(status, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT));
            refreshVoiceUi();
            return;
        }
        InputConnection ic = getCurrentInputConnection();
        Ctx c = context(ic);
        long now = System.currentTimeMillis();
        if (c.word.isEmpty() && fixTail(ic) != null) {
            center.addView(undoChip());
            return;
        }
        if (c.word.isEmpty() && Updater.ready(this) && ic != null) {
            CharSequence tb = ic.getTextBeforeCursor(1, 0);
            if (tb == null || tb.length() == 0) { // only in an empty field, so it never gets in the way of typing
                center.addView(updateChip());
                return;
            }
        }
        String smsCode = Codes.fresh();
        if (c.word.isEmpty() && smsCode != null) {
            center.addView(codeChip(smsCode));
            return;
        }
        if (c.word.isEmpty() && clips != null) {
            if (clips.freshShot != null && now - clips.freshShot.addedMs < FRESH_MS) {
                center.addView(shotChip(clips.freshShot));
                return;
            }
            if (clips.freshText != null && now - clips.freshTextAt < FRESH_MS) {
                center.addView(textChip(clips.freshText));
                return;
            }
        }
        List<String> s = Collections.emptyList();
        EditorInfo info = getCurrentInputEditorInfo();
        boolean noSuggest = !suggestionsAllowed(info);
        Predictor p = noSuggest ? null : Predictor.get(this, lang, this::refreshStrip);
        if (p != null) {
            if (!c.word.isEmpty()) {
                s = p.complete(c.word, c.prev, 3);
            } else {
                s = p.predict(c.prev, shift || Predictor.START.equals(c.prev) && wantsCaps(), 3);
            }
        }
        String[] slots = {s.size() > 1 ? s.get(1) : "", s.size() > 0 ? s.get(0) : "", s.size() > 2 ? s.get(2) : ""};
        for (int i = 0; i < 3; i++) {
            if (i > 0) {
                View d = new View(this);
                d.setBackgroundColor(t.divider);
                center.addView(d, new LinearLayout.LayoutParams(dp(1), dp(20)));
            }
            TextView tv = label(slots[i], 18, t.text);
            if (i == 1) {
                tv.setTypeface(Typeface.DEFAULT_BOLD);
            }
            tv.setBackground(pressable());
            final String w = slots[i];
            tv.setOnClickListener(v -> {
                if (!w.isEmpty()) {
                    haptic(v);
                    pick(w);
                }
            });
            center.addView(tv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1));
        }
    }

    private View textChip(String text) {
        LinearLayout chip = chipBase();
        TextView ic = label("📋", 15, t.text);
        chip.addView(ic, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT));
        TextView tv = label(text.replace('\n', ' '), 15, t.text);
        tv.setPadding(dp(6), 0, dp(4), 0);
        tv.setMaxWidth(dp(200));
        chip.addView(tv, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT));
        chip.setOnClickListener(v -> {
            haptic(v);
            pasteText(text);
            clips.freshText = null;
            refreshSoon();
        });
        return chip;
    }

    private View shotChip(Clips.Shot shot) {
        LinearLayout chip = chipBase();
        ImageView img = new ImageView(this);
        img.setScaleType(ImageView.ScaleType.CENTER_CROP);
        img.setClipToOutline(true);
        img.setBackground(roundBg(t.key, dp(6)));
        chip.addView(img, new LinearLayout.LayoutParams(dp(32), dp(32)));
        TextView tv = label("Skrinshotni qo‘yish", 15, t.text);
        tv.setPadding(dp(8), 0, dp(4), 0);
        chip.addView(tv, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT));
        new Thread(() -> {
            Bitmap b = clips.thumbnail(shot.uri, dp(96));
            if (b != null) {
                ui.post(() -> img.setImageBitmap(b));
            }
        }, "ovoz-thumb").start();
        chip.setOnClickListener(v -> {
            haptic(v);
            insertShot(shot);
            clips.freshShot = null;
            refreshSoon();
        });
        return chip;
    }

    private LinearLayout chipBase() {
        LinearLayout chip = new LinearLayout(this);
        chip.setOrientation(LinearLayout.HORIZONTAL);
        chip.setGravity(Gravity.CENTER_VERTICAL);
        chip.setPadding(dp(8), dp(4), dp(12), dp(4));
        chip.setBackground(roundBg(t.key, dp(20)));
        chip.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(40)));
        return chip;
    }

    private void flash(String s) {
        flashText = s;
        ui.removeCallbacks(flashEnd);
        ui.postDelayed(flashEnd, 3000);
        refreshStrip();
    }

    // ---- panels ----------------------------------------------------------------------

    private View keysPanel(String[][] rows) {
        LinearLayout p = new LinearLayout(this);
        p.setOrientation(LinearLayout.VERTICAL);
        // Every row fills the whole width, in every language: the letters of a row share what the
        // shift / backspace keys leave over, so there are no empty gaps at the sides.
        final float total = 12f;
        final float special = 1.4f;
        for (String[] row : rows) {
            LinearLayout r = new LinearLayout(this);
            r.setOrientation(LinearLayout.HORIZONTAL);
            int specials = 0;
            for (String k : row) {
                if (isWide(k)) {
                    specials++;
                }
            }
            int letters = Math.max(1, row.length - specials);
            float letterW = (total - specials * special) / letters;
            for (String k : row) {
                KeyView kv = makeKey(k);
                float w = isWide(k) ? special : letterW;
                r.addView(kv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, w));
            }
            p.addView(r, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(rowDp())));
        }
        updateLetterLabels();
        return p;
    }

    private static boolean isWide(String k) {
        return k.equals("⇧") || k.equals("⌫") || k.equals("=\\<") || k.equals("?123");
    }

    private KeyView makeKey(String k) {
        KeyView kv;
        switch (k) {
            case "=\\<":
            case "?123":
                kv = new KeyView(this, t, k, k, null, KeyView.Style.SPECIAL, 16);
                break;
            case "⇧":
                kv = new KeyView(this, t, k, "⇧", null, KeyView.Style.SPECIAL, letterSp() * 0.85f);
                shiftKey = kv;
                break;
            case "⌫":
                kv = new KeyView(this, t, k, "⌫", null, KeyView.Style.SPECIAL, letterSp() * 0.8f);
                break;
            default: {
                String alt = altFor(k);
                // Corner hints only for digits, like Gboard; other extras stay hidden.
                String hint = alt != null && (Character.isDigit(alt.charAt(0)) || mode == Mode.SYMBOLS) ? alt : null;
                kv = new KeyView(this, t, k, k, hint, KeyView.Style.LETTER, letterSp());
                if (mode == Mode.LETTERS) {
                    letterKeys.add(kv);
                }
                break;
            }
        }
        kv.setOnTouchListener(new KeyTouch(kv));
        return kv;
    }

    private void buildBottom() {
        bottom.removeAllViews();
        KeyView sym = new KeyView(this, t, "123", mode == Mode.SYMBOLS ? "ABC" : "?123", null, KeyView.Style.SPECIAL, 18);
        sym.setPill(true);
        addBottom(sym, 1.5f);
        addBottom(new KeyView(this, t, ",", ",", "☺", KeyView.Style.SPECIAL, letterSp() * 0.85f), 1f);
        addBottom(new KeyView(this, t, "🌐", "@globe", null, KeyView.Style.SPECIAL, 18), 1f);
        addBottom(new KeyView(this, t, "space", lang.label, null, KeyView.Style.LETTER, 15), 4.4f);
        addBottom(new KeyView(this, t, ".", ".", null, KeyView.Style.SPECIAL, letterSp() * 0.9f), 1f);
        if (!typing()) {
            addBottom(new KeyView(this, t, "⌫", "⌫", null, KeyView.Style.SPECIAL, letterSp() * 0.75f), 1.3f);
        }
        KeyView enter = new KeyView(this, t, "↵", enterLabel(), null, KeyView.Style.ACCENT, 20);
        enter.setPill(true);
        addBottom(enter, 1.6f);
    }

    private void addBottom(KeyView kv, float weight) {
        kv.setOnTouchListener(new KeyTouch(kv));
        bottom.addView(kv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, weight));
    }

    private View toolsPanel() {
        LinearLayout p = new LinearLayout(this);
        p.setOrientation(LinearLayout.VERTICAL);
        p.setPadding(dp(2), dp(2), dp(2), 0);
        String tr = translateTo.isEmpty() ? "o‘chiq" : "→ " + Translator.label(translateTo);
        String target = Translator.label(trTarget());
        // two pages of six; swipe right-to-left for the second one
        String[][][] pages = {
                {{"@clip", "Bufer (matn, skrinshot)", "clip"}, {"@smile", "Emoji", "emoji"},
                        {"@star", "Saqlanganlar", "saved"}, {"@mic", "Ovozli tarjima " + tr, "vtr"},
                        {"@translate", "Matnni tarjima → " + target, "ttr"}, {"@save", "Matnni saqlash", "savecur"}},
                {{"@image", "Skrinshotlar", "shots"}, {"@globe", "Tarjima tili → " + target, "tlang"},
                        {"@keyboard", "Tillar", "langs"},
                        {"@done", "Avto-tuzatish: " + (autoFixOn() ? "yoqiq" : "o‘chiq"), "autofix"},
                        {"@settings", "Sozlamalar", "settings"}, {"@grid", "Boshqa klaviatura", "other"}},
                {{"@theme", "Mavzu: " + themeName(), "theme"},
                        {"@size", "Harf: " + LETTER_NAME[letterIdx()], "lsize"},
                        {"@height", "Tugma balandligi: " + ROW_NAME[rowIdx()], "rowh"},
                        {"@phone", "Tebranish: " + (prefs().getBoolean("haptic", true) ? "yoqiq" : "o‘chiq"), "vibe"},
                        {"@reset", "Standart holat", "reset"}, {"@settings", "Yangilanish, ruxsatlar", "settings"}}};
        final int pageW = getResources().getDisplayMetrics().widthPixels - dp(4);
        final HorizontalScrollView hs = new HorizontalScrollView(this) {
            @Override
            public void fling(int velocityX) {
                // no free fling: a swipe moves exactly one page
            }
        };
        hs.setHorizontalScrollBarEnabled(false);
        hs.setOverScrollMode(View.OVER_SCROLL_NEVER);
        LinearLayout all = new LinearLayout(this);
        all.setOrientation(LinearLayout.HORIZONTAL);
        for (String[][] items : pages) {
            LinearLayout page = new LinearLayout(this);
            page.setOrientation(LinearLayout.VERTICAL);
            for (int row = 0; row < 3; row++) {
                LinearLayout r = new LinearLayout(this);
                r.setOrientation(LinearLayout.HORIZONTAL);
                for (int c = 0; c < 2; c++) {
                    String[] tile = items[row * 2 + c];
                    r.addView(tile(tile[0], tile[1], tile[2]), new LinearLayout.LayoutParams(0,
                            ViewGroup.LayoutParams.MATCH_PARENT, 1));
                }
                page.addView(r, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(62)));
            }
            all.addView(page, new LinearLayout.LayoutParams(pageW, ViewGroup.LayoutParams.MATCH_PARENT));
        }
        hs.addView(all);
        p.addView(hs, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(62 * 3)));

        // page dots
        final LinearLayout dots = new LinearLayout(this);
        dots.setOrientation(LinearLayout.HORIZONTAL);
        dots.setGravity(Gravity.CENTER);
        final View[] dot = new View[pages.length];
        for (int k = 0; k < pages.length; k++) {
            dot[k] = new View(this);
            LinearLayout.LayoutParams dl = new LinearLayout.LayoutParams(dp(7), dp(7));
            dl.setMargins(dp(4), 0, dp(4), 0);
            dots.addView(dot[k], dl);
        }
        p.addView(dots, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(20)));

        final int[] shown = {-1};
        final boolean[] touching = {false};
        final Runnable paint = () -> {
            int cur = Math.max(0, Math.min(pages.length - 1, Math.round(hs.getScrollX() / (float) pageW)));
            if (cur != shown[0]) {
                shown[0] = cur;
                for (int k = 0; k < dot.length; k++) {
                    dot[k].setBackground(roundBg(k == cur ? t.text : t.hint, dp(4)));
                }
            }
        };
        final int[] startPage = {0};
        hs.setOnTouchListener((v, ev) -> {
            int a = ev.getActionMasked();
            if (a == MotionEvent.ACTION_DOWN) {
                touching[0] = true;
                startPage[0] = Math.max(0, Math.min(pages.length - 1, Math.round(hs.getScrollX() / (float) pageW)));
            } else if (a == MotionEvent.ACTION_UP || a == MotionEvent.ACTION_CANCEL) {
                touching[0] = false;
                int dx = hs.getScrollX() - startPage[0] * pageW;
                int dest = startPage[0];
                if (dx > pageW / 10) {
                    dest++;
                } else if (dx < -pageW / 10) {
                    dest--;
                }
                final int tp = Math.max(0, Math.min(pages.length - 1, dest));
                v.post(() -> hs.smoothScrollTo(tp * pageW, 0));
            }
            return false;
        });
        hs.setOnScrollChangeListener((v, x, y, ox, oy) -> paint.run());
        paint.run();
        return p;
    }

    private View tile(String icon, String text, String action) {
        LinearLayout v = new LinearLayout(this);
        v.setOrientation(LinearLayout.HORIZONTAL);
        v.setGravity(Gravity.CENTER_VERTICAL);
        v.setPadding(dp(14), 0, dp(8), 0);
        boolean on = (action.equals("vtr") && !translateTo.isEmpty()) || (action.equals("autofix") && autoFixOn());
        v.setBackground(roundBg(on ? t.accent : t.key, dp(20)));
        LinearLayout.LayoutParams m = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT);
        v.setLayoutParams(m);
        int fg = on ? t.onAccent : t.text;
        ImageView iv = new ImageView(this);
        iv.setImageDrawable(Icons.drawable(icon.startsWith("@") ? icon.substring(1) : "close", fg));
        v.addView(iv, new LinearLayout.LayoutParams(dp(22), dp(22)));
        TextView l = label(text, 14, fg);
        l.setGravity(Gravity.CENTER_VERTICAL | Gravity.START);
        l.setSingleLine(true);
        l.setEllipsize(TextUtils.TruncateAt.END);
        l.setPadding(dp(10), 0, dp(2), 0);
        v.addView(l, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1));
        if (action.equals("clip") || action.equals("shots") || action.equals("emoji") || action.equals("saved")
                || action.equals("langs")) {
            ImageView ch = new ImageView(this);
            ch.setImageDrawable(Icons.drawable("chevron", on ? t.onAccent : t.hint));
            v.addView(ch, new LinearLayout.LayoutParams(dp(20), dp(20)));
        }
        FrameLayout wrap = new FrameLayout(this);
        wrap.setPadding(dp(2), dp(2), dp(2), dp(2));
        wrap.addView(v);
        v.setOnClickListener(x -> {
            haptic(x);
            switch (action) {
                case "clip":
                    setMode(Mode.CLIPBOARD);
                    break;
                case "shots":
                    setMode(Mode.SHOTS);
                    break;
                case "emoji":
                    setMode(Mode.EMOJI);
                    break;
                case "saved":
                    setMode(Mode.SAVED);
                    break;
                case "savecur":
                    saveFieldText();
                    break;
                case "vtr":
                    setTranslateTo(translateTo.isEmpty() ? trTarget() : "");
                    if (!translateTo.isEmpty()) {
                        setMode(Mode.LETTERS);
                        toggleMic();
                    } else {
                        setMode(Mode.TOOLS);
                    }
                    break;
                case "ttr":
                    translateField();
                    break;
                case "tlang":
                    nextTarget();
                    break;
                case "langs":
                    setMode(Mode.LANGS);
                    break;
                case "theme": {
                    String cur = prefs().getString("theme", "dark");
                    prefs().edit().putString("theme", cur.equals("dark") ? "light" : cur.equals("light") ? "auto" : "dark").apply();
                    rebuildUi();
                    break;
                }
                case "lsize":
                    prefs().edit().putInt("letter_size", (letterIdx() + 1) % LETTER_SP.length).apply();
                    setMode(Mode.TOOLS);
                    flash("Harf o‘lchami: " + LETTER_NAME[letterIdx()]);
                    break;
                case "rowh":
                    prefs().edit().putInt("row_height", (rowIdx() + 1) % ROW_HEIGHTS.length).apply();
                    rebuildUi();
                    break;
                case "vibe":
                    prefs().edit().putBoolean("haptic", !prefs().getBoolean("haptic", true)).apply();
                    setMode(Mode.TOOLS);
                    break;
                case "reset":
                    prefs().edit().remove("theme").remove("letter_size").remove("row_height").remove("haptic").apply();
                    rebuildUi();
                    break;
                case "autofix":
                    prefs().edit().putBoolean(KEY_AUTOFIX, !autoFixOn()).apply();
                    setMode(Mode.TOOLS);
                    break;
                case "other":
                    picker();
                    break;
                default: {
                    Intent in = new Intent(this, MainActivity.class);
                    in.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    startActivity(in);
                }
            }
        });
        return wrap;
    }

    private View clipboardPanel() {
        ScrollView sv = new ScrollView(this);
        LinearLayout list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        list.setPadding(dp(4), dp(2), dp(4), dp(4));
        sv.addView(list);
        addShotsRow(list); // screenshots first, then the copied texts
        List<String> items = clips.items();
        if (items.isEmpty()) {
            list.addView(label("Hali hech narsa nusxalanmagan. Biror matnni nusxalang — u shu yerda chiqadi.",
                    14, t.hint), new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(120)));
            return sv;
        }
        for (int i = 0; i < items.size(); i += 2) {
            LinearLayout r = new LinearLayout(this);
            r.setOrientation(LinearLayout.HORIZONTAL);
            for (int c = 0; c < 2; c++) {
                if (i + c >= items.size()) {
                    r.addView(new View(this), new LinearLayout.LayoutParams(0, 1, 1));
                    continue;
                }
                final String s = items.get(i + c);
                TextView card = new TextView(this);
                card.setText(s);
                card.setTextColor(t.text);
                card.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
                card.setMaxLines(3);
                card.setEllipsize(TextUtils.TruncateAt.END);
                card.setPadding(dp(10), dp(8), dp(10), dp(8));
                card.setBackground(roundBg(t.key, dp(10)));
                card.setOnClickListener(v -> {
                    haptic(v);
                    pasteText(s);
                });
                card.setOnLongClickListener(v -> {
                    clips.remove(s);
                    setMode(Mode.CLIPBOARD);
                    flash("O‘chirildi");
                    return true;
                });
                // ☆ keeps this text for good in "Saqlanganlar"
                FrameLayout cell = new FrameLayout(this);
                cell.addView(card, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT));
                final boolean kept = saved.has(s);
                TextView star = label(kept ? "★" : "☆", 18, kept ? t.accent : t.hint);
                star.setOnClickListener(v -> {
                    haptic(v);
                    if (kept) {
                        saved.remove(s);
                    } else {
                        saved.add(s);
                        flash("Saqlandi");
                    }
                    setMode(Mode.CLIPBOARD);
                });
                FrameLayout.LayoutParams sp = new FrameLayout.LayoutParams(dp(34), dp(34), Gravity.TOP | Gravity.END);
                cell.addView(star, sp);
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(70), 1);
                lp.setMargins(dp(3), dp(3), dp(3), dp(3));
                r.addView(cell, lp);
            }
            list.addView(r);
        }
        TextView clear = label("Hammasini tozalash", 14, t.red);
        clear.setOnClickListener(v -> {
            clips.clear();
            setMode(Mode.CLIPBOARD);
        });
        list.addView(clear, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(40)));
        return sv;
    }

    /** Saves the selected text, or else the whole text of the field, for good. */
    private void saveFieldText() {
        InputConnection ic = getCurrentInputConnection();
        if (ic == null) {
            flash("Matn maydoni yo‘q");
            return;
        }
        CharSequence sel = ic.getSelectedText(0);
        String text;
        if (sel != null && sel.length() > 0) {
            text = sel.toString();
        } else {
            CharSequence b = ic.getTextBeforeCursor(5000, 0);
            CharSequence a = ic.getTextAfterCursor(5000, 0);
            text = (b == null ? "" : b.toString()) + (a == null ? "" : a.toString());
        }
        flash(saved.add(text) ? "Saqlandi" : "Saqlash uchun matn yo‘q");
    }

    private View savedPanel() {
        ScrollView sv = new ScrollView(this);
        LinearLayout list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        list.setPadding(dp(4), dp(2), dp(4), dp(4));
        sv.addView(list);
        TextView add = label("＋ Maydondagi matnni saqlash", 14, t.onAccent);
        add.setBackground(roundBg(t.accent, dp(16)));
        add.setOnClickListener(v -> {
            haptic(v);
            saveFieldText();
            setMode(Mode.SAVED);
        });
        LinearLayout.LayoutParams alp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(36));
        alp.setMargins(dp(3), dp(3), dp(3), dp(3));
        list.addView(add, alp);
        List<String> items = saved.items();
        if (items.isEmpty()) {
            list.addView(label("Hali hech narsa saqlanmagan. Buferdagi ☆ ni bosing yoki yuqoridagi tugma bilan "
                    + "maydondagi matnni saqlang.", 14, t.hint),
                    new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(90)));
            return sv;
        }
        for (int i = 0; i < items.size(); i += 2) {
            LinearLayout r = new LinearLayout(this);
            r.setOrientation(LinearLayout.HORIZONTAL);
            for (int c = 0; c < 2; c++) {
                if (i + c >= items.size()) {
                    r.addView(new View(this), new LinearLayout.LayoutParams(0, 1, 1));
                    continue;
                }
                final String s = items.get(i + c);
                TextView card = new TextView(this);
                card.setText(s);
                card.setTextColor(t.text);
                card.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
                card.setMaxLines(3);
                card.setEllipsize(TextUtils.TruncateAt.END);
                card.setPadding(dp(10), dp(8), dp(10), dp(8));
                card.setBackground(roundBg(t.key, dp(10)));
                card.setOnClickListener(v -> {
                    haptic(v);
                    pasteText(s);
                });
                card.setOnLongClickListener(v -> {
                    saved.remove(s);
                    setMode(Mode.SAVED);
                    flash("Saqlanganlardan o‘chirildi");
                    return true;
                });
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(70), 1);
                lp.setMargins(dp(3), dp(3), dp(3), dp(3));
                r.addView(card, lp);
            }
            list.addView(r);
        }
        TextView hint = label("Bosing — qo‘yiladi · bosib turing — o‘chiriladi", 12, t.hint);
        list.addView(hint, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(30)));
        return sv;
    }

    private View shotsPanel() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        addShotsRow(box);
        return box;
    }

    /** The newest screenshots in a row (or the button that asks for permission to see them). */
    private boolean picking;
    private final List<Clips.Shot> picked = new ArrayList<>();
    private static final int MAX_PICK = 10;

    private int pickedIndex(Clips.Shot s) {
        for (int i = 0; i < picked.size(); i++) {
            if (picked.get(i).uri.equals(s.uri)) {
                return i;
            }
        }
        return -1;
    }

    private void togglePick(Clips.Shot s) {
        int i = pickedIndex(s);
        if (i >= 0) {
            picked.remove(i);
        } else if (picked.size() < MAX_PICK) {
            picked.add(s);
        } else {
            flash("Eng ko‘pi bilan 10 ta rasm");
        }
        if (picked.isEmpty()) {
            picking = false;
        }
    }

    /** Sends the chosen pictures one after another (a field takes one picture per step). */
    private void insertShots(List<Clips.Shot> shots) {
        picking = false;
        picked.clear();
        if (shots.isEmpty()) {
            return;
        }
        if (shots.size() == 1) {
            insertShot(shots.get(0));
            return;
        }
        flash("Rasmlar tayyorlanmoqda…");
        new Thread(() -> {
            List<Uri> uris = new ArrayList<>();
            List<String> mimes = new ArrayList<>();
            for (Clips.Shot sh : shots) {
                try {
                    uris.add(clips.share(sh));
                    mimes.add(sh.mime);
                } catch (Exception ignored) {
                    // skip this one
                }
            }
            ui.post(() -> commitImages(uris, mimes));
        }, "ovoz-shots-send").start();
    }

    private static boolean acceptsImage(EditorInfo info, String mime) {
        if (info != null && info.contentMimeTypes != null) {
            for (String m : info.contentMimeTypes) {
                if (ClipDescription.compareMimeTypes(mime, m)) {
                    return true;
                }
            }
        }
        return false;
    }

    private void commitImages(List<Uri> uris, List<String> mimes) {
        if (uris.isEmpty()) {
            flash("Rasmlarni ochib bo‘lmadi");
            return;
        }
        if (acceptsImage(getCurrentInputEditorInfo(), mimes.get(0)) && getCurrentInputConnection() != null) {
            sendNextImage(uris, mimes, 0, 0);
            return;
        }
        // The field takes no pictures: all of them go on the clipboard for the app's own Paste.
        ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm != null) {
            ClipData d = new ClipData("Skrinshotlar", new String[]{mimes.get(0)}, new ClipData.Item(uris.get(0)));
            for (int i = 1; i < uris.size(); i++) {
                d.addItem(new ClipData.Item(uris.get(i)));
            }
            cm.setPrimaryClip(d);
            flash(uris.size() + " ta rasm nusxalandi — ilovada «Qo‘yish»ni bosing");
        }
    }

    private void sendNextImage(List<Uri> uris, List<String> mimes, int i, int okCount) {
        if (i >= uris.size()) {
            flash(okCount + " ta rasm qo‘yildi");
            if (mode != Mode.LETTERS) {
                setMode(Mode.LETTERS);
            }
            return;
        }
        InputConnection ic = getCurrentInputConnection();
        boolean ok = false;
        if (ic != null) {
            InputContentInfo content = new InputContentInfo(uris.get(i),
                    new ClipDescription("Skrinshot", new String[]{mimes.get(i)}));
            ok = ic.commitContent(content, InputConnection.INPUT_CONTENT_GRANT_READ_URI_PERMISSION, null);
        }
        flash("Rasm " + (i + 1) + "/" + uris.size());
        final int done = okCount + (ok ? 1 : 0);
        ui.postDelayed(() -> sendNextImage(uris, mimes, i + 1, done), 900);
    }

    private void addShotsRow(LinearLayout parent) {
        if (!clips.canReadImages()) {
            LinearLayout v = new LinearLayout(this);
            v.setOrientation(LinearLayout.VERTICAL);
            v.setGravity(Gravity.CENTER);
            v.addView(label("Skrinshotlarni ko‘rish uchun rasmlarga ruxsat kerak.", 14, t.hint));
            TextView b = label("Ruxsat berish", 15, t.onAccent);
            b.setBackground(roundBg(t.accent, dp(18)));
            b.setPadding(dp(18), 0, dp(18), 0);
            b.setOnClickListener(x -> {
                Intent in = new Intent(this, MainActivity.class);
                in.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                in.putExtra(MainActivity.EXTRA_ASK_PHOTOS, true);
                startActivity(in);
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(38));
            lp.topMargin = dp(10);
            v.addView(b, lp);
            parent.addView(v, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(90)));
            return;
        }
        // hold a picture to start choosing: up to 10 at once, then "Yuborish"
        parent.addView(label("Skrinshotlar · rasmni bosib turing: bir nechtasini tanlash (10 tagacha)", 12, t.hint),
                new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(24)));
        final LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER);
        bar.setVisibility(View.GONE);
        final TextView send = label("Yuborish (0)", 14, t.onAccent);
        send.setBackground(roundBg(t.accent, dp(18)));
        send.setPadding(dp(18), 0, dp(18), 0);
        final TextView cancel = label("Bekor qilish", 14, t.text);
        cancel.setBackground(roundBg(t.key, dp(18)));
        cancel.setPadding(dp(18), 0, dp(18), 0);
        LinearLayout.LayoutParams bl = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(36));
        bl.setMargins(dp(4), dp(2), dp(4), dp(2));
        bar.addView(send, bl);
        bar.addView(cancel, bl);
        parent.addView(bar, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        final List<Runnable> refresh = new ArrayList<>();
        final Runnable update = () -> {
            bar.setVisibility(picking ? View.VISIBLE : View.GONE);
            send.setText("Yuborish (" + picked.size() + ")");
            for (Runnable r : refresh) {
                r.run();
            }
        };
        send.setOnClickListener(v -> {
            haptic(v);
            insertShots(new ArrayList<>(picked));
        });
        cancel.setOnClickListener(v -> {
            haptic(v);
            picking = false;
            picked.clear();
            update.run();
        });
        HorizontalScrollView hs = new HorizontalScrollView(this);
        hs.setHorizontalScrollBarEnabled(false);
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setPadding(dp(4), dp(4), dp(4), dp(6));
        hs.addView(row);
        new Thread(() -> {
            List<Clips.Shot> shots = clips.screenshots(24);
            ui.post(() -> {
                if (shots.isEmpty()) {
                    row.addView(label("Skrinshotlar topilmadi", 14, t.hint),
                            new LinearLayout.LayoutParams(dp(300), ViewGroup.LayoutParams.MATCH_PARENT));
                }
                for (Clips.Shot s : shots) {
                    FrameLayout cell = new FrameLayout(this);
                    ImageView img = new ImageView(this);
                    img.setScaleType(ImageView.ScaleType.CENTER_CROP);
                    img.setClipToOutline(true);
                    img.setBackground(roundBg(t.key, dp(10)));
                    TextView tick = label("✓", 14, t.onAccent);
                    tick.setBackground(roundBg(t.accent, dp(12)));
                    tick.setVisibility(View.GONE);
                    img.setOnClickListener(v -> {
                        haptic(v);
                        if (picking) {
                            togglePick(s);
                            update.run();
                        } else {
                            insertShot(s);
                        }
                    });
                    img.setOnLongClickListener(v -> {
                        haptic(v);
                        picking = true;
                        togglePick(s);
                        update.run();
                        return true;
                    });
                    refresh.add(() -> {
                        boolean on = pickedIndex(s) >= 0;
                        tick.setVisibility(on ? View.VISIBLE : View.GONE);
                        img.setAlpha(on ? 0.55f : 1f);
                    });
                    cell.addView(img, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.MATCH_PARENT));
                    FrameLayout.LayoutParams tl = new FrameLayout.LayoutParams(dp(24), dp(24), Gravity.TOP | Gravity.END);
                    tl.setMargins(0, dp(4), dp(4), 0);
                    cell.addView(tick, tl);
                    LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(64), dp(112));
                    lp.setMargins(dp(4), 0, dp(4), 0);
                    row.addView(cell, lp);
                    new Thread(() -> {
                        Bitmap b = clips.thumbnail(s.uri, dp(160));
                        if (b != null) {
                            ui.post(() -> img.setImageBitmap(b));
                        }
                    }, "ovoz-thumb").start();
                }
                update.run();
            });
        }, "ovoz-shots").start();
        parent.addView(hs, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
    }

    private View emojiPanel() {
        ScrollView sv = new ScrollView(this);
        LinearLayout list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        sv.addView(list);
        int cols = 8;
        for (int i = 0; i < EMOJI.length; i += cols) {
            LinearLayout r = new LinearLayout(this);
            r.setOrientation(LinearLayout.HORIZONTAL);
            for (int c = 0; c < cols; c++) {
                if (i + c >= EMOJI.length) {
                    r.addView(new View(this), new LinearLayout.LayoutParams(0, 1, 1));
                    continue;
                }
                final String e = EMOJI[i + c];
                TextView tv = label(e, 24, t.text);
                tv.setBackground(pressable());
                tv.setOnClickListener(v -> {
                    haptic(v);
                    InputConnection ic = getCurrentInputConnection();
                    if (ic != null) {
                        finishComposing(ic);
                        ic.commitText(e, 1);
                    }
                });
                r.addView(tv, new LinearLayout.LayoutParams(0, dp(46), 1));
            }
            list.addView(r);
        }
        // the bottom key row is gone, so the emoji list has its own backspace
        FrameLayout box = new FrameLayout(this);
        box.addView(sv);
        View del = circle("⌫", 20, false);
        del.setOnClickListener(v -> {
            haptic(v);
            deleteOne();
        });
        FrameLayout.LayoutParams dl = new FrameLayout.LayoutParams(dp(46), dp(46), Gravity.BOTTOM | Gravity.END);
        dl.setMargins(0, 0, dp(10), dp(10));
        box.addView(del, dl);
        return box;
    }

    // ---- the languages that are switched on ---------------------------------------------

    static final String KEY_LANGS = "langs";
    private boolean addingLang;

    /** Languages on the keyboard: Uzbek and Russian to begin with; the one in use is never left out. */
    private List<Lang> enabledLangs() {
        List<Lang> out = new ArrayList<>();
        String saved = prefs().getString(KEY_LANGS, null);
        if (saved == null) {
            out.add(Lang.UZ_LATN);
            out.add(Lang.RU);
        } else {
            for (String n : saved.split(",")) {
                Lang l = Lang.find(n.trim());
                if (l != null && !out.contains(l)) {
                    out.add(l);
                }
            }
        }
        if (lang != null && !out.contains(lang)) {
            out.add(lang);
        }
        if (out.isEmpty()) {
            out.add(Lang.UZ_LATN);
        }
        return out;
    }

    private void saveLangs(List<Lang> l) {
        StringBuilder b = new StringBuilder();
        for (Lang x : l) {
            if (b.length() > 0) {
                b.append(',');
            }
            b.append(x.name());
        }
        prefs().edit().putString(KEY_LANGS, b.toString()).apply();
    }

    private void addLang(Lang l) {
        List<Lang> en = enabledLangs();
        if (!en.contains(l)) {
            en.add(l);
        }
        saveLangs(en);
        addingLang = false;
        selectLang(l);
        setMode(Mode.LETTERS);
        flash(l.label + " qo‘shildi");
    }

    private void removeLang(Lang l) {
        List<Lang> en = enabledLangs();
        if (en.size() <= 1) {
            flash("Kamida bitta til qolishi kerak");
            return;
        }
        en.remove(l);
        saveLangs(en);
        if (l == lang) {
            lang = en.get(0);
            prefs().edit().putString(KEY_LANG, lang.name()).apply();
            Predictor.get(this, lang, this::refreshSoon);
        }
        setMode(Mode.LANGS);
        flash(l.label + " o‘chirildi");
    }

    private View langPanel() {
        LinearLayout p = new LinearLayout(this);
        p.setOrientation(LinearLayout.VERTICAL);
        p.setPadding(dp(4), dp(4), dp(4), 0);
        List<Lang> en = enabledLangs();
        List<View> cells = new ArrayList<>();
        if (!addingLang) {
            for (Lang l : en) {
                KeyView kv = new KeyView(this, t, "lang", l.label, l.shortName,
                        l == lang ? KeyView.Style.ACCENT : KeyView.Style.LETTER, 16);
                kv.setOnClickListener(v -> {
                    haptic(v);
                    selectLang(l);
                    setMode(Mode.LETTERS);
                });
                FrameLayout cell = new FrameLayout(this);
                cell.addView(kv, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT));
                if (en.size() > 1) {
                    TextView x = label("✕", 15, l == lang ? t.onAccent : t.hint);
                    x.setOnClickListener(v -> {
                        haptic(v);
                        removeLang(l);
                    });
                    cell.addView(x, new FrameLayout.LayoutParams(dp(34), dp(34), Gravity.TOP | Gravity.END));
                }
                cells.add(cell);
            }
            if (en.size() < Lang.values().length) {
                KeyView add = new KeyView(this, t, "add", "＋ Til qo‘shish", null, KeyView.Style.SPECIAL, 15);
                add.setOnClickListener(v -> {
                    haptic(v);
                    addingLang = true;
                    setMode(Mode.LANGS);
                });
                cells.add(add);
            }
            KeyView other = new KeyView(this, t, "other", "Boshqa klaviatura", null, KeyView.Style.SPECIAL, 15);
            other.setOnClickListener(v -> {
                haptic(v);
                picker();
            });
            cells.add(other);
        } else {
            for (Lang l : Lang.values()) {
                if (en.contains(l)) {
                    continue;
                }
                KeyView kv = new KeyView(this, t, "lang", "＋ " + l.label, l.shortName, KeyView.Style.LETTER, 16);
                kv.setOnClickListener(v -> {
                    haptic(v);
                    addLang(l);
                });
                cells.add(kv);
            }
            KeyView back = new KeyView(this, t, "back", "← Orqaga", null, KeyView.Style.SPECIAL, 15);
            back.setOnClickListener(v -> {
                haptic(v);
                addingLang = false;
                setMode(Mode.LANGS);
            });
            cells.add(back);
        }
        for (int i = 0; i < cells.size(); i += 2) {
            LinearLayout r = new LinearLayout(this);
            r.setOrientation(LinearLayout.HORIZONTAL);
            for (int c = 0; c < 2; c++) {
                if (i + c < cells.size()) {
                    r.addView(cells.get(i + c), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1));
                } else {
                    r.addView(new View(this), new LinearLayout.LayoutParams(0, 1, 1));
                }
            }
            p.addView(r, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(52)));
        }
        return p;
    }

    private View voicePanel() {
        LinearLayout v = new LinearLayout(this);
        v.setOrientation(LinearLayout.VERTICAL);
        v.setGravity(Gravity.CENTER_HORIZONTAL);

        // translation switch: off / EN / RU / UZ / TJ
        LinearLayout tr = new LinearLayout(this);
        tr.setOrientation(LinearLayout.HORIZONTAL);
        tr.setGravity(Gravity.CENTER);
        tr.addView(label("Tarjima:", 13, t.hint), new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT));
        List<String[]> opts = new ArrayList<>();
        opts.add(new String[]{"", "Yo‘q"});
        Collections.addAll(opts, Translator.TARGETS);
        for (String[] o : opts) {
            boolean on = o[0].equals(translateTo);
            TextView c = label(o[1], 13, on ? t.onAccent : t.text);
            c.setBackground(roundBg(on ? t.accent : t.key, dp(13)));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(46), dp(26));
            lp.setMargins(dp(3), 0, dp(3), 0);
            c.setOnClickListener(x -> {
                haptic(x);
                if (Recognizer.get().isRunning()) {
                    flash("Avval to‘xtating");
                    return;
                }
                setTranslateTo(o[0]);
                setMode(Mode.VOICE);
            });
            tr.addView(c, lp);
        }
        v.addView(tr, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(32)));

        preview = new TextView(this);
        preview.setTextColor(t.text);
        preview.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        preview.setGravity(Gravity.CENTER);
        preview.setMaxLines(2);
        preview.setEllipsize(TextUtils.TruncateAt.START);
        preview.setPadding(dp(16), 0, dp(16), 0);
        v.addView(preview, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(44)));

        micButton = new MicButton(this, t);
        micButton.setOnClickListener(x -> {
            haptic(x);
            toggleMic();
        });
        v.addView(micButton, new LinearLayout.LayoutParams(dp(86), dp(86)));
        return v;
    }

    // ---- keys --------------------------------------------------------------------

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
                case "🌐":
                    longFired = true;
                    k.setPressed(false);
                    hideBubble();
                    setMode(Mode.LANGS); // hold the globe: list of languages
                    return;
                case "space":
                    longFired = true;
                    k.setPressed(false);
                    picker();
                    return;
                case ",":
                    longFired = true;
                    k.setPressed(false);
                    hideBubble();
                    setMode(Mode.EMOJI);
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
            case ".":
                return "?";
            case "space":
            case "🌐":
            case "123":
            case "↵":
            case "⇧":
            case ",":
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
                refreshStrip();
                return;
            }
            case "123":
                sym2 = false;
                setMode(mode == Mode.SYMBOLS ? Mode.LETTERS : Mode.SYMBOLS);
                return;
            case "=\\<":
                sym2 = true;
                setMode(Mode.SYMBOLS);
                return;
            case "?123":
                sym2 = false;
                setMode(Mode.SYMBOLS);
                return;
            case "🌐": {
                // tap the globe: next language
                List<Lang> en = enabledLangs();
                Lang next = en.get((en.indexOf(lang) + 1) % en.size());
                selectLang(next);
                flash(next.label);
                return;
            }
            case "space":
                space();
                if (mode == Mode.SYMBOLS && !numericField) {
                    sym2 = false;
                    setMode(Mode.LETTERS); // a space on the symbol keys brings the letters back
                }
                return;
            case "↵":
                enter();
                return;
            default:
                typeText(k.text());
        }
    }

    private void typeText(String s) {
        if (trActive) {
            trType(s);
            return;
        }
        InputConnection ic = getCurrentInputConnection();
        if (ic == null) {
            return;
        }
        finishComposing(ic);
        boolean punct = s.length() == 1 && ".,!?:;".indexOf(s.charAt(0)) >= 0;
        if (punct) {
            if (!autoCorrect(ic)) {
                learnCurrentWord(ic);
            }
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
            autoCaps();
        } else {
            ic.commitText(s, 1);
            autoSpace = false;
            if (mode == Mode.LETTERS && shift && !capsLock) {
                shift = false;
                updateLetterLabels();
            }
        }
        refreshSoon();
    }

    private void space() {
        if (trActive) {
            if (trBuf.length() > 0 && trBuf.charAt(trBuf.length() - 1) != ' ') {
                trType(" ");
            }
            return;
        }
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
            if (!autoCorrect(ic)) {
                learnCurrentWord(ic);
            }
            ic.commitText(" ", 1);
            lastSpaceAt = now;
            autoSpace = false;
        }
        autoCaps();
        refreshSoon();
    }

    private void deleteOne() {
        if (trActive) {
            trBackspace();
            return;
        }
        InputConnection ic = getCurrentInputConnection();
        if (ic == null) {
            return;
        }
        finishComposing(ic);
        autoSpace = false;
        if (undoFix(ic)) {
            refreshSoon();
            return;
        }
        CharSequence sel = ic.getSelectedText(0);
        if (sel != null && sel.length() > 0) {
            ic.commitText("", 1);
        } else {
            CharSequence b = ic.getTextBeforeCursor(2, 0);
            if (b != null && b.length() == 2 && Character.isSurrogatePair(b.charAt(0), b.charAt(1))) {
                ic.deleteSurroundingText(2, 0);
            } else {
                sendDownUpKeyEvents(KeyEvent.KEYCODE_DEL);
            }
        }
        refreshSoon();
    }

    private void enter() {
        if (trActive) {
            trCommit();
            return;
        }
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
            return "@enter";
        }
        switch (info.imeOptions & EditorInfo.IME_MASK_ACTION) {
            case EditorInfo.IME_ACTION_GO:
                return "@go";
            case EditorInfo.IME_ACTION_SEARCH:
                return "@search";
            case EditorInfo.IME_ACTION_SEND:
                return "@send";
            case EditorInfo.IME_ACTION_NEXT:
                return "@next";
            case EditorInfo.IME_ACTION_DONE:
                return "@done";
            default:
                return "@enter";
        }
    }

    private void selectLang(Lang l) {
        if (Recognizer.get().isRunning()) {
            Recognizer.get().stop();
        }
        lang = l;
        prefs().edit().putString(KEY_LANG, l.name()).apply();
        Predictor.get(this, l, this::refreshSoon);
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
        }
        if (shiftKey != null) {
            shiftKey.setText(capsLock ? "⇪" : "⇧");
            shiftKey.setActive(shift || capsLock);
        }
    }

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

    // ---- paste, pictures, translation ---------------------------------------------------

    private void pasteText(String s) {
        InputConnection ic = getCurrentInputConnection();
        if (ic == null) {
            return;
        }
        finishComposing(ic);
        ic.commitText(s, 1);
        autoSpace = false;
        Predictor p = Predictor.get(this, lang, null);
        if (p != null && !isPasswordish(getCurrentInputEditorInfo())) {
            p.learnText(s);
        }
        if (mode != Mode.LETTERS && mode != Mode.SYMBOLS) {
            setMode(Mode.LETTERS);
        }
    }

    private void insertShot(Clips.Shot shot) {
        flash("Rasm tayyorlanmoqda…");
        new Thread(() -> {
            Uri uri;
            try {
                uri = clips.share(shot);
            } catch (Exception e) {
                ui.post(() -> flash("Rasmni ochib bo‘lmadi"));
                return;
            }
            final Uri u = uri;
            ui.post(() -> commitImage(u, shot.mime));
        }, "ovoz-shot").start();
    }

    private void commitImage(Uri uri, String mime) {
        EditorInfo info = getCurrentInputEditorInfo();
        InputConnection ic = getCurrentInputConnection();
        boolean accepts = false;
        if (info != null && info.contentMimeTypes != null) {
            for (String m : info.contentMimeTypes) {
                if (ClipDescription.compareMimeTypes(mime, m)) {
                    accepts = true;
                    break;
                }
            }
        }
        if (accepts && ic != null) {
            InputContentInfo content = new InputContentInfo(uri, new ClipDescription("Skrinshot", new String[]{mime}));
            boolean ok = ic.commitContent(content, InputConnection.INPUT_CONTENT_GRANT_READ_URI_PERMISSION, null);
            flash(ok ? "Rasm qo‘yildi" : "Bu ilova rasmni qabul qilmadi");
            if (ok && mode != Mode.LETTERS) {
                setMode(Mode.LETTERS);
            }
            return;
        }
        // The field takes no pictures: put it on the clipboard so the app's own Paste can use it.
        ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm != null) {
            ClipData d = new ClipData("Skrinshot", new String[]{mime}, new ClipData.Item(uri));
            cm.setPrimaryClip(d);
            flash("Rasm nusxalandi — ilovada «Qo‘yish»ni bosing");
        }
    }

    private String trTarget() {
        return prefs().getString("tr_target", "en");
    }

    private void setTranslateTo(String code) {
        translateTo = code;
        prefs().edit().putString(KEY_TR, code).apply();
        if (!code.isEmpty()) {
            prefs().edit().putString("tr_target", code).apply();
        }
    }

    private static String langCode(Lang l) {
        return l.code.substring(0, 2);
    }

    /** Translates the selection, or everything before the cursor, in place. */
    private void translateField() {
        InputConnection ic = getCurrentInputConnection();
        if (ic == null) {
            return;
        }
        finishComposing(ic);
        CharSequence sel = ic.getSelectedText(0);
        final boolean selection = sel != null && sel.length() > 0;
        final String text = selection ? sel.toString() : String.valueOf(ic.getTextBeforeCursor(4000, 0));
        if (text.trim().isEmpty() || text.equals("null")) {
            flash("Tarjima uchun avval matn yozing");
            return;
        }
        final String to = trTarget();
        flash("Tarjima qilinmoqda → " + Translator.label(to) + "…");
        Translator.translate(text, "auto", to, new Translator.Done() {
            @Override
            public void ok(String r) {
                InputConnection c = getCurrentInputConnection();
                if (c == null) {
                    return;
                }
                c.beginBatchEdit();
                if (selection) {
                    c.commitText(r, 1);
                } else {
                    CharSequence now = c.getTextBeforeCursor(4000, 0);
                    if (now != null && now.toString().equals(text)) {
                        c.deleteSurroundingText(text.length(), 0);
                    }
                    c.commitText(r, 1);
                }
                c.endBatchEdit();
                flash("Tarjima qilindi → " + Translator.label(to));
                setMode(Mode.LETTERS);
            }

            @Override
            public void fail(String m) {
                flash(m);
            }
        });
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

    private boolean wantsCaps() {
        EditorInfo info = getCurrentInputEditorInfo();
        return info != null && (info.inputType & EditorInfo.TYPE_TEXT_FLAG_CAP_SENTENCES) != 0;
    }

    /**
     * Word suggestions are shown in every ordinary text field, search boxes and address bars included
     * (those ask for "no suggestions" because they show their own, but the keyboard's words still help).
     * Not in password and e-mail fields, nor in number fields. Learning stays off wherever isPasswordish().
     */
    private static boolean suggestionsAllowed(EditorInfo info) {
        if (info == null || (info.inputType & EditorInfo.TYPE_MASK_CLASS) != EditorInfo.TYPE_CLASS_TEXT) {
            return false;
        }
        int var = info.inputType & EditorInfo.TYPE_MASK_VARIATION;
        return var != EditorInfo.TYPE_TEXT_VARIATION_PASSWORD
                && var != EditorInfo.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
                && var != EditorInfo.TYPE_TEXT_VARIATION_WEB_PASSWORD
                && var != EditorInfo.TYPE_TEXT_VARIATION_EMAIL_ADDRESS
                && var != EditorInfo.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS;
    }

    private static boolean isPasswordish(EditorInfo info) {
        if (info == null) {
            return true;
        }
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

    // ---- autocorrect ------------------------------------------------------------------

    private String fixOriginal;
    private String fixCorrected;
    private final Set<String> noFix = new HashSet<>();

    private boolean autoFixOn() {
        return prefs().getBoolean(KEY_AUTOFIX, true);
    }

    /**
     * Called as a space or punctuation is about to follow the word: swaps a misspelt word for the one that
     * was meant ("salpm" → "salom"). Backspace right after, or the chip on the strip, puts the typed word back.
     */
    private boolean autoCorrect(InputConnection ic) {
        fixOriginal = null;
        EditorInfo info = getCurrentInputEditorInfo();
        if (!autoFixOn() || mode != Mode.LETTERS || info == null || isPasswordish(info)
                || (info.inputType & EditorInfo.TYPE_TEXT_FLAG_NO_SUGGESTIONS) != 0) {
            return false;
        }
        int var = info.inputType & EditorInfo.TYPE_MASK_VARIATION;
        if (var == EditorInfo.TYPE_TEXT_VARIATION_EMAIL_ADDRESS || var == EditorInfo.TYPE_TEXT_VARIATION_URI
                || var == EditorInfo.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS
                || var == EditorInfo.TYPE_TEXT_VARIATION_PERSON_NAME || var == EditorInfo.TYPE_TEXT_VARIATION_FILTER) {
            return false;
        }
        CharSequence after = ic.getTextAfterCursor(1, 0);
        if (after != null && after.length() > 0 && !Character.isWhitespace(after.charAt(0))) {
            return false; // in the middle of a word
        }
        Ctx c = context(ic);
        if (c.word.isEmpty() || noFix.contains(Predictor.norm(c.word))) {
            return false;
        }
        if (Character.isUpperCase(c.word.charAt(0)) && !Predictor.START.equals(c.prev)) {
            return false; // probably a name
        }
        Predictor p = Predictor.get(this, lang, null);
        if (p == null) {
            return false;
        }
        String fix = p.correct(c.word, c.prev);
        if (fix == null || fix.equals(c.word)) {
            return false;
        }
        ic.deleteSurroundingText(c.word.length(), 0);
        ic.commitText(fix, 1);
        p.learn(c.prev, fix);
        fixOriginal = c.word;
        fixCorrected = fix;
        return true;
    }

    /** What stands after the corrected word (a space or punctuation) while the fix can still be undone, else null. */
    private String fixTail(InputConnection ic) {
        if (fixOriginal == null || ic == null) {
            return null;
        }
        CharSequence b = ic.getTextBeforeCursor(fixCorrected.length() + 3, 0);
        if (b == null) {
            return null;
        }
        String s = b.toString();
        int at = s.lastIndexOf(fixCorrected);
        if (at < 0) {
            return null;
        }
        String tail = s.substring(at + fixCorrected.length());
        if (tail.isEmpty() || tail.length() > 2) {
            return null;
        }
        for (int i = 0; i < tail.length(); i++) {
            if (Character.isLetterOrDigit(tail.charAt(i))) {
                return null;
            }
        }
        return tail;
    }

    /** Puts the word as it was typed back, without the space after it, and stops correcting that word. */
    private boolean undoFix(InputConnection ic) {
        String tail = fixTail(ic);
        if (tail == null) {
            return false;
        }
        ic.deleteSurroundingText(fixCorrected.length() + tail.length(), 0);
        ic.commitText(fixOriginal, 1);
        noFix.add(Predictor.norm(fixOriginal));
        Predictor p = Predictor.get(this, lang, null);
        if (p != null) {
            p.learn(null, fixOriginal);
            p.learn(null, fixOriginal); // known from now on
        }
        fixOriginal = null;
        autoSpace = false;
        return true;
    }

    // ---- look: theme, navigation bar, rebuilding -----------------------------------------

    private String themeName() {
        String m = prefs().getString("theme", "dark");
        return m.equals("light") ? "Oq" : m.equals("auto") ? "Avto" : "Qora";
    }

    /** Builds the whole keyboard again (a new theme or key height needs it), staying on the functions panel. */
    private void rebuildUi() {
        View v = onCreateInputView();
        setInputView(v);
        applyNavBar();
    }

    /** The phone's bottom bar (back / home) takes the keyboard's colour, black or white. */
    private void applyNavBar() {
        try {
            android.app.Dialog d = getWindow();
            android.view.Window w = d == null ? null : d.getWindow();
            if (w == null || t == null) {
                return;
            }
            w.addFlags(android.view.WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS);
            w.setNavigationBarColor(t.bg);
            if (android.os.Build.VERSION.SDK_INT >= 26) {
                View dec = w.getDecorView();
                int f = dec.getSystemUiVisibility();
                f = t.dark ? (f & ~View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR) : (f | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR);
                dec.setSystemUiVisibility(f);
            }
        } catch (Exception ignored) {
            // some phones do not let a keyboard colour that bar
        }
    }

    // ---- the translate window (like Gboard's): type here, the translation goes into the field --------

    private boolean trActive;
    private final StringBuilder trBuf = new StringBuilder();
    private String trResultText = "";
    private int trSeq;
    private TextView trField;
    private TextView trResult;
    private final Runnable trRun = this::trTranslate;
    private boolean trStale;
    private boolean sym2;
    private boolean numericField;
    private String tickerText = "";

    private static String langName(String code) {
        switch (code) {
            case "auto": return "Avtomatik";
            case "en": return "Inglizcha";
            case "ru": return "Ruscha";
            case "uz": return "O‘zbekcha";
            case "tg": return "Tojikcha";
            default: return code.toUpperCase(Locale.ROOT);
        }
    }

    private String trSrc() {
        return prefs().getString("tr_src", "auto");
    }

    private void enterTranslate() {
        trBuf.setLength(0);
        trResultText = "";
        trActive = true;
        setMode(Mode.LETTERS);
    }

    private void exitTranslate() {
        trActive = false;
        trBuf.setLength(0);
        trResultText = "";
        trSeq++;
        ui.removeCallbacks(trRun);
        setMode(Mode.LETTERS);
    }

    /** The box above the keys: the little text field and the translation under it. */
    private View trWrap(View keys) {
        if (!trActive) {
            return keys;
        }
        LinearLayout v = new LinearLayout(this);
        v.setOrientation(LinearLayout.VERTICAL);
        trField = new TextView(this);
        trField.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        trField.setTextColor(t.text);
        trField.setHintTextColor(t.hint);
        trField.setHint("Tarjima qilish uchun shu yerga matn kiriting");
        trField.setGravity(Gravity.CENTER_VERTICAL);
        trField.setMaxLines(2);
        trField.setPadding(dp(14), 0, dp(14), 0);
        GradientDrawable border = new GradientDrawable();
        border.setCornerRadius(dp(14));
        border.setStroke(dp(2), t.accent);
        border.setColor(0);
        trField.setBackground(border);
        LinearLayout.LayoutParams fl = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(46));
        fl.setMargins(dp(3), dp(2), dp(3), 0);
        v.addView(trField, fl);
        trResult = label("", 14, t.accent);
        trResult.setGravity(Gravity.CENTER_VERTICAL | Gravity.START);
        trResult.setPadding(dp(16), 0, dp(12), 0);
        trResult.setSingleLine(true);
        trResult.setEllipsize(TextUtils.TruncateAt.END);
        trResult.setOnClickListener(x -> {
            haptic(x);
            trCommit();
        });
        v.addView(trResult, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(28)));
        v.addView(keys);
        trShow();
        return v;
    }

    private void trShow() {
        if (trField != null) {
            trField.setText(trBuf.toString());
        }
        if (trResult != null) {
            if (!trResultText.isEmpty()) {
                trResult.setText(trResultText + "   ✓ qo‘yish");
                trResult.setTextColor(t.accent);
            } else {
                trResult.setText(trBuf.length() == 0 ? "Tarjima shu yerda chiqadi" : "Tarjima qilinmoqda…");
                trResult.setTextColor(t.hint);
            }
        }
    }

    private void trType(String s) {
        trBuf.append(s);
        if (mode == Mode.LETTERS && shift && !capsLock) {
            shift = false;
            updateLetterLabels();
        }
        trChanged();
    }

    private void trBackspace() {
        int n = trBuf.length();
        if (n == 0) {
            return;
        }
        boolean pair = n >= 2 && Character.isSurrogatePair(trBuf.charAt(n - 2), trBuf.charAt(n - 1));
        trBuf.setLength(n - (pair ? 2 : 1));
        trChanged();
    }

    private void trChanged() {
        trStale = true;
        trSeq++;
        ui.removeCallbacks(trRun);
        if (trBuf.toString().trim().isEmpty()) {
            trResultText = "";
        } else {
            ui.postDelayed(trRun, 120); // live: translated on (almost) every letter; the old result stays until the new one lands
        }
        trShow();
    }

    private void trTranslate() {
        final String text = trBuf.toString().trim();
        if (text.isEmpty()) {
            return;
        }
        final int seq = ++trSeq;
        final String from = trSrc();
        final String to = trTarget();
        if (from.equals(to)) {
            trResultText = text;
            trStale = false;
            trShow();
            return;
        }
        Translator.translate(text, from, to, new Translator.Done() {
            @Override
            public void ok(String r) {
                if (seq == trSeq && trActive) {
                    trResultText = r;
                    trStale = false;
                    trShow();
                }
            }

            @Override
            public void fail(String m) {
                if (seq == trSeq && trActive && trResult != null) {
                    trResult.setText(m);
                    trResult.setTextColor(t.red);
                }
            }
        });
    }

    /** Puts the translation into the field the person is writing in (translating first if it is not ready). */
    private void trCommit() {
        if (trBuf.toString().trim().isEmpty()) {
            return;
        }
        if (!trResultText.isEmpty() && !trStale) {
            trInsert(trResultText);
            return;
        }
        ui.removeCallbacks(trRun);
        final int seq = ++trSeq;
        final String text = trBuf.toString().trim();
        if (trSrc().equals(trTarget())) {
            trInsert(text);
            return;
        }
        Translator.translate(text, trSrc(), trTarget(), new Translator.Done() {
            @Override
            public void ok(String r) {
                if (seq == trSeq && trActive) {
                    trInsert(r);
                }
            }

            @Override
            public void fail(String m) {
                if (seq == trSeq && trActive && trResult != null) {
                    trResult.setText(m);
                    trResult.setTextColor(t.red);
                }
            }
        });
    }

    private void trInsert(String r) {
        InputConnection ic = getCurrentInputConnection();
        if (ic != null) {
            finishComposing(ic);
            ic.commitText(r + " ", 1);
        }
        exitTranslate();
        flash("Tarjima qo‘yildi");
    }

    private TextView trChip(String text, View.OnClickListener l) {
        TextView c = label(text, 15, t.text);
        c.setPadding(dp(16), 0, dp(16), 0);
        c.setBackground(roundBg(t.closeBg, dp(20)));
        c.setOnClickListener(l);
        return c;
    }

    /** Top of the window: [from language] ⇄ [to language]; "Avtomatik" finds the language by itself. */
    private void addTrChips() {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(38));
        lp.setMargins(dp(4), 0, dp(4), 0);
        center.addView(trChip(langName(trSrc()), v -> {
            haptic(v);
            String[] order = {"auto", "uz", "ru", "en", "tg"};
            int at = 0;
            for (int k = 0; k < order.length; k++) {
                if (order[k].equals(trSrc())) {
                    at = k;
                }
            }
            prefs().edit().putString("tr_src", order[(at + 1) % order.length]).apply();
            trChanged();
            refreshStrip();
        }), lp);
        ImageView sw = new ImageView(this);
        sw.setImageDrawable(Icons.drawable("swap", t.text));
        sw.setPadding(dp(8), dp(8), dp(8), dp(8));
        sw.setOnClickListener(v -> {
            haptic(v);
            String src = trSrc();
            String dst = trTarget();
            if (src.equals("auto")) { // nothing to swap with: the target becomes the source
                src = dst;
                dst = langCode(lang).equals(dst) ? "en" : langCode(lang);
            } else {
                String tmp = src;
                src = dst;
                dst = tmp;
            }
            prefs().edit().putString("tr_src", src).putString("tr_target", dst).apply();
            trChanged();
            refreshStrip();
        });
        center.addView(sw, new LinearLayout.LayoutParams(dp(40), dp(40)));
        center.addView(trChip(langName(trTarget()), v -> {
            haptic(v);
            String cur = trTarget();
            int at = 0;
            for (int k = 0; k < Translator.TARGETS.length; k++) {
                if (Translator.TARGETS[k][0].equals(cur)) {
                    at = k;
                }
            }
            prefs().edit().putString("tr_target", Translator.TARGETS[(at + 1) % Translator.TARGETS.length][0]).apply();
            trChanged();
            refreshStrip();
        }), lp);
    }

    // ---- translation languages in the functions strip ----------------------------------

    /** The language to translate into: EN → RU → UZ → TJ → EN … */
    private void nextTarget() {
        String cur = trTarget();
        int at = 0;
        for (int k = 0; k < Translator.TARGETS.length; k++) {
            if (Translator.TARGETS[k][0].equals(cur)) {
                at = k;
            }
        }
        String next = Translator.TARGETS[(at + 1) % Translator.TARGETS.length][0];
        prefs().edit().putString("tr_target", next).apply();
        if (!translateTo.isEmpty()) {
            setTranslateTo(next);
        }
        setMode(Mode.TOOLS);
    }

    /** A plain icon button for the toolbar; {@code badge} is a few letters in the corner (may be null). */
    private View toolButton(String icon, String badge, View.OnClickListener click, View.OnLongClickListener hold) {
        FrameLayout f = new FrameLayout(this);
        ImageView iv = new ImageView(this);
        iv.setImageDrawable(Icons.drawable(icon, t.icon));
        f.addView(iv, new FrameLayout.LayoutParams(dp(26), dp(26), Gravity.CENTER));
        if (badge != null) {
            TextView b = label(badge, 10, t.accent);
            b.setTypeface(Typeface.DEFAULT_BOLD);
            f.addView(b, new FrameLayout.LayoutParams(dp(22), dp(14), Gravity.CENTER_HORIZONTAL | Gravity.BOTTOM));
        }
        f.setBackground(pressable());
        f.setOnClickListener(click);
        if (hold != null) {
            f.setOnLongClickListener(hold);
        }
        return f;
    }

    /** Like Gboard's top row: emoji, translate (tap: translate the text; hold: next language), settings. */
    private void addToolbar() {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1);
        center.addView(toolButton("smile", null, v -> {
            haptic(v);
            setMode(Mode.EMOJI);
        }, null), lp);
        center.addView(toolButton("translate", Translator.label(trTarget()), v -> {
            haptic(v);
            enterTranslate();
        }, v -> {
            haptic(v);
            translateField(); // hold: translate the text that is already in the field, in place
            return true;
        }), lp);
        center.addView(toolButton("settings", null, v -> {
            haptic(v);
            Intent in = new Intent(this, MainActivity.class);
            in.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(in);
        }, null), lp);
    }

    private View undoChip() {
        LinearLayout chip = chipBase();
        TextView ic = label("↶", 18, t.accent);
        chip.addView(ic, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT));
        TextView tv = label(fixOriginal, 16, t.text);
        tv.setPadding(dp(8), 0, dp(4), 0);
        chip.addView(tv, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT));
        chip.setOnClickListener(v -> {
            haptic(v);
            undoFix(getCurrentInputConnection());
            refreshSoon();
        });
        return chip;
    }

    private void learnCurrentWord(InputConnection ic) {
        EditorInfo info = getCurrentInputEditorInfo();
        if (isPasswordish(info)) {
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
        tickerText = "";
        r.start(this, lang, this);
        if (mode != Mode.VOICE) {
            buildStrip();
            refreshStrip();
        }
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
        String text = fixDictation(join(committed, partial));
        if (preview != null) {
            preview.setText(text);
        }
        tickerText = text;
        if (status != null && mode != Mode.VOICE && !text.isEmpty()) {
            status.setText(text);
        }
        if (!translateTo.isEmpty()) {
            return; // the translation goes in at the end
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
    public void onFinal(String raw) {
        final String text = fixDictation(raw);
        if (micButton != null) {
            micButton.setLevel(0);
        }
        if (!text.isEmpty()) {
            Predictor p = Predictor.get(this, lang, null);
            if (p != null) {
                p.learnText(text);
            }
        }
        if (!translateTo.isEmpty() && !text.isEmpty() && !translateTo.equals(langCode(lang))) {
            final String to = translateTo;
            final String pre = prefix;
            if (status != null) {
                status.setText("Tarjima qilinmoqda → " + Translator.label(to) + "…");
            }
            Translator.translate(text, langCode(lang), to, new Translator.Done() {
                @Override
                public void ok(String r) {
                    busy = false;
                    InputConnection ic = getCurrentInputConnection();
                    if (ic != null) {
                        ic.commitText(pre + r, 1);
                    }
                    if (preview != null) {
                        preview.setText(r);
                    }
                    refreshVoiceUi();
                }

                @Override
                public void fail(String m) {
                    busy = false;
                    InputConnection ic = getCurrentInputConnection();
                    if (ic != null) {
                        ic.commitText(pre + text, 1); // keep what was said
                    }
                    refreshVoiceUi();
                    if (status != null) {
                        status.setText(m);
                    }
                }
            });
            return;
        }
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
        refreshVoiceUi();
        if (text.isEmpty()) {
            if (status != null) {
                status.setText("Hech narsa eshitilmadi — yana urinib ko‘ring");
            } else {
                flash("Hech narsa eshitilmadi");
            }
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
        } else {
            flash("Xato: " + message);
        }
    }

    private void finishComposing(InputConnection ic) {
        if (composing) {
            ic.finishComposingText();
            composing = false;
        }
    }

    private void refreshVoiceUi() {
        if (status == null) {
            return;
        }
        boolean on = Recognizer.get().isRunning();
        if (micButton != null) {
            micButton.setActive(on);
        }
        if (mode != Mode.VOICE) {
            if (!on && !busy) { // finished: the bar goes back to suggestions
                status = null;
                buildStrip();
                refreshStrip();
                return;
            }
            if (busy && !on) {
                status.setText("Yakunlanmoqda…");
                status.setTextColor(t.hint);
            } else if (tickerText.isEmpty()) {
                status.setText("Gapiring… · " + lang.label);
                status.setTextColor(t.hint);
            } else {
                status.setText(tickerText);
                status.setTextColor(t.text);
            }
            return;
        }
        String tr = translateTo.isEmpty() ? "" : " → " + Translator.label(translateTo);
        if (on) {
            status.setText("Gapiring… · " + lang.label + tr);
            status.setTextColor(t.text);
        } else if (busy) {
            status.setText("Yakunlanmoqda…");
            status.setTextColor(t.hint);
        } else {
            status.setText("Mikrofonni bosing · " + lang.label + tr);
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

    private TextView label(String s, int sp, int color) {
        TextView v = new TextView(this);
        v.setText(s);
        v.setTextColor(color);
        v.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        v.setGravity(Gravity.CENTER);
        v.setSingleLine(true);
        v.setEllipsize(TextUtils.TruncateAt.END);
        v.setPadding(dp(4), 0, dp(4), 0);
        return v;
    }

    /** A round button; "@name" shows an icon from Icons, anything else is text. */
    private View circle(String s, int sp, boolean on) {
        if (s.startsWith("@")) {
            ImageView iv = new ImageView(this);
            iv.setScaleType(ImageView.ScaleType.CENTER);
            iv.setImageDrawable(new android.graphics.drawable.InsetDrawable(
                    Icons.drawable(s.substring(1), on ? t.onAccent : t.text), dp(9)));
            GradientDrawable bg = new GradientDrawable();
            bg.setShape(GradientDrawable.OVAL);
            bg.setColor(on ? t.accent : t.key);
            iv.setBackground(bg);
            return iv;
        }
        TextView v = label(s, sp, on ? t.onAccent : t.text);
        v.setPadding(0, 0, 0, 0);
        GradientDrawable d = new GradientDrawable();
        d.setShape(GradientDrawable.OVAL);
        d.setColor(on ? t.accent : t.key);
        v.setBackground(d);
        return v;
    }

    private LinearLayout.LayoutParams square(int sizeDp) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(sizeDp), dp(sizeDp));
        lp.setMargins(dp(4), 0, dp(4), 0);
        return lp;
    }

    private GradientDrawable roundBg(int color, int radius) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(radius);
        return d;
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
        if (!prefs().getBoolean("haptic", true)) {
            return;
        }
        v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
    }

    private static final int[] LETTER_SP = {24, 30, 36, 42};
    private static final String[] LETTER_NAME = {"Kichik", "O‘rta", "Katta", "Juda katta"};
    private static final int[] ROW_HEIGHTS = {48, 54, 60};
    private static final String[] ROW_NAME = {"Past", "O‘rta", "Baland"};

    private int letterIdx() {
        return Math.max(0, Math.min(LETTER_SP.length - 1, prefs().getInt("letter_size", 1)));
    }

    private float letterSp() {
        return LETTER_SP[letterIdx()];
    }

    private int rowIdx() {
        return Math.max(0, Math.min(ROW_HEIGHTS.length - 1, prefs().getInt("row_height", 1)));
    }

    private int rowDp() {
        return ROW_HEIGHTS[rowIdx()];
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
