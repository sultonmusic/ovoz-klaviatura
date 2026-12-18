package uz.sulton.ovoz;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.provider.Settings;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.InputMethodInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.List;

/** Setup: microphone permission, turning the keyboard on, choosing it, and a field to try it. */
public class MainActivity extends Activity {

    static final String EXTRA_ASK_MIC = "ask_mic";
    static final String EXTRA_ASK_PHOTOS = "ask_photos";
    private static final int REQ_MIC = 1;
    private static final int REQ_PHOTOS = 2;
    private static final int REQ_SMS = 3;

    private static final int BG = 0xFF000000;
    private static final int CARD = 0xFF1C1D20;
    private static final int TEXT = 0xFFF2F3F5;
    private static final int MUTED = 0xFF9AA0AA;
    private static final int ACCENT = 0xFF3D7BFF;
    private static final int OK = 0xFF2FBF71;

    private Button micBtn;
    private Button enableBtn;
    private Button chooseBtn;
    private Button photosBtn;
    private Button smsBtn;
    private Button fixBtn;
    private Button updBtn;
    private TextView updText;
    private Updater.Info found;
    private boolean updBusy;
    private String updNote = "";
    private TextView modelState;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().setStatusBarColor(BG);
        getWindow().setNavigationBarColor(BG);

        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(BG);
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(dp(20), dp(28), dp(20), dp(28));
        scroll.addView(col);

        TextView title = text("Ovoz Klaviatura", 28, TEXT);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        col.addView(title);
        TextView sub = text("Gapiring — matn o‘zi yoziladi. O‘zbek, Тоҷикӣ, Русский, English. "
                + "Ovozni aniqlash telefonning o‘zida ishlaydi: ovozingiz hech qayerga yuborilmaydi.", 15, MUTED);
        sub.setPadding(0, dp(6), 0, dp(20));
        col.addView(sub);

        updBtn = button(v -> onUpdateClick());
        LinearLayout updCard = card();
        updCard.addView(text("Yangilanish", 17, TEXT));
        updText = text("", 14, MUTED);
        updText.setPadding(0, dp(4), 0, dp(10));
        updCard.addView(updText);
        updCard.addView(updBtn, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(48)));
        col.addView(updCard);

        micBtn = button(v -> requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, REQ_MIC));
        col.addView(step("1. Mikrofonga ruxsat", "Ovozni eshitish uchun kerak.", micBtn));

        enableBtn = button(v -> startActivity(new Intent(Settings.ACTION_INPUT_METHOD_SETTINGS)));
        col.addView(step("2. Klaviaturani yoqish",
                "Ochilgan ro‘yxatda «Ovoz Klaviatura»ni yoqing.", enableBtn));

        chooseBtn = button(v -> {
            InputMethodManager imm = (InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
            imm.showInputMethodPicker();
        });
        col.addView(step("3. Klaviaturani tanlash",
                "Klaviaturalar ro‘yxatidan «Ovoz Klaviatura»ni tanlang.", chooseBtn));

        photosBtn = button(v -> requestPermissions(new String[]{photosPermission()}, REQ_PHOTOS));
        col.addView(step("4. Rasmlarga ruxsat (ixtiyoriy)",
                "Skrinshot olganingizda klaviaturada «Skrinshot» chiqadi va uni bir bosishda qo‘yasiz.", photosBtn));

        smsBtn = button(v -> requestPermissions(new String[]{Manifest.permission.RECEIVE_SMS}, REQ_SMS));
        col.addView(step("5. SMS kodlari (ixtiyoriy)",
                "Tasdiqlash kodi SMS bilan kelganda klaviaturada faqat raqamlar chiqadi, kod kiritiladigan joyga esa o‘zi qo‘yiladi. "
                        + "SMS matni saqlanmaydi va hech qayerga yuborilmaydi.", smsBtn));

        fixBtn = button(v -> {
            android.content.SharedPreferences pr = getSharedPreferences(KeyboardService.PREFS, MODE_PRIVATE);
            pr.edit().putBoolean(KeyboardService.KEY_AUTOFIX, !pr.getBoolean(KeyboardService.KEY_AUTOFIX, true)).apply();
            refresh();
        });
        col.addView(step("6. Avtomatik tuzatish",
                "Xato yozilgan so‘z (masalan, «salpm») probel bosilganda o‘zi tuzatiladi. "
                        + "Orqaga qaytarish: darhol ⌫ bosing yoki tepadagi so‘zni bosing.", fixBtn));

        LinearLayout tryCard = card();
        tryCard.addView(text("7. Sinab ko‘ring", 17, TEXT));
        TextView hint = text("Pastdagi maydonga bosing, so‘ng ko‘k mikrofon tugmasini bosib gapiring.", 14, MUTED);
        hint.setPadding(0, dp(4), 0, dp(10));
        tryCard.addView(hint);
        EditText field = new EditText(this);
        field.setMinLines(4);
        field.setGravity(Gravity.TOP | Gravity.START);
        field.setTextColor(TEXT);
        field.setHintTextColor(MUTED);
        field.setHint("Bu yerga yozing yoki gapiring…");
        field.setBackground(round(0xFF262A33, dp(10)));
        field.setPadding(dp(12), dp(12), dp(12), dp(12));
        tryCard.addView(field);
        col.addView(tryCard);

        modelState = text("", 13, MUTED);
        modelState.setPadding(0, dp(14), 0, 0);
        col.addView(modelState);

        TextView about = text("Nutqni aniqlash: tinyasr (github.com/dkaraush/tinyasr), GPL-3.0. "
                + "Klaviatura: ⊞ — funksiyalar (bufer, skrinshot, emoji, tarjima), 🎤 — ovozli yozish, "
                + "🌐 bosish — keyingi til, bosib turish — tillar ro‘yxati. Tarjima uchun internet kerak.", 12, MUTED);
        about.setPadding(0, dp(10), 0, 0);
        col.addView(about);

        setContentView(scroll);
        prepareModels();
        checkUpdate();

        if (getIntent().getBooleanExtra(EXTRA_ASK_MIC, false) && !micGranted()) {
            requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, REQ_MIC);
        } else if (getIntent().getBooleanExtra(EXTRA_ASK_PHOTOS, false) && !photosGranted()) {
            requestPermissions(new String[]{photosPermission()}, REQ_PHOTOS);
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        refresh();
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) {
            refresh(); // after the keyboard picker closes
        }
    }

    @Override
    public void onRequestPermissionsResult(int code, String[] perms, int[] results) {
        super.onRequestPermissionsResult(code, perms, results);
        refresh();
    }

    private void prepareModels() {
        if (Store.ready(this)) {
            modelState.setText("✓ Ovoz modellari tayyor");
            return;
        }
        modelState.setText("Ovoz modellari tayyorlanmoqda… (faqat birinchi marta)");
        new Thread(() -> {
            String msg;
            try {
                Store.prepare(this);
                msg = "✓ Ovoz modellari tayyor";
            } catch (Exception e) {
                msg = "Model xatosi: " + e.getMessage();
            }
            final String m = msg;
            runOnUiThread(() -> modelState.setText(m));
        }, "ovoz-prepare").start();
    }

    // ---- updates ---------------------------------------------------------------

    private int cur() {
        return Updater.installed(this);
    }

    private String versionText() {
        return cur() > 0 ? "1.3." + cur() : "1.3 (mahalliy)";
    }

    private void refreshUpdate() {
        if (updBtn == null || updBusy) {
            return;
        }
        String label;
        String body;
        if (Updater.ready(this)) {
            body = "Yangi versiya yuklab olingan va o‘rnatishga tayyor. Android «Yangilansinmi?» deb so‘raydi: «Yangilash»ni bosing.";
            label = "O‘rnatish";
        } else if (found != null && Updater.isNewer(this, found)) {
            body = "Yangi versiya bor: " + found.tag + " (hozirgi: " + versionText() + "). Wi-Fi bo‘lsa o‘zi yuklab oladi.";
            label = "Yuklab olish";
        } else {
            body = "Hozirgi versiya: " + versionText() + updNote;
            label = "Yangilanishni tekshirish";
        }
        updText.setText(body);
        mark(updBtn, false, label, label);
    }

    private void checkUpdate() {
        updBusy = true;
        updText.setText("Tekshirilmoqda…");
        new Thread(() -> {
            Updater.Info i = Updater.latest();
            runOnUiThread(() -> {
                updBusy = false;
                found = i;
                updNote = i == null ? " · tekshirib bo‘lmadi (internetni tekshiring)"
                        : (Updater.isNewer(this, i) ? "" : " · eng so‘nggisi o‘rnatilgan ✓");
                refreshUpdate();
                if (i != null && Updater.isNewer(this, i) && !Updater.ready(this) && !Updater.metered(this)) {
                    downloadUpdate(); // on Wi-Fi it just goes ahead
                }
            });
        }, "ovoz-check").start();
    }

    private void downloadUpdate() {
        if (found == null || updBusy) {
            return;
        }
        updBusy = true;
        mark(updBtn, false, "Yuklanmoqda…", "Yuklanmoqda…");
        final Updater.Info f = found;
        new Thread(() -> {
            String err = null;
            try {
                Updater.download(this, f, pc -> runOnUiThread(() -> updText.setText("Yuklab olinmoqda… " + pc + "%")));
            } catch (Exception e) {
                err = "Yuklab bo‘lmadi: " + e.getMessage();
            }
            final String m = err;
            runOnUiThread(() -> {
                updBusy = false;
                if (m != null) {
                    updNote = " · " + m;
                }
                refreshUpdate();
            });
        }, "ovoz-download").start();
    }

    private void onUpdateClick() {
        if (updBusy) {
            return;
        }
        if (Updater.ready(this)) {
            new Thread(() -> {
                String msg;
                try {
                    msg = Updater.install(this) ? "O‘rnatish oynasi ochiladi…"
                            : "Avval «Noma’lum manbalardan o‘rnatish»ga ruxsat bering, so‘ng yana «O‘rnatish»ni bosing";
                } catch (Exception e) {
                    msg = "O‘rnatib bo‘lmadi: " + e.getMessage();
                }
                final String m = msg;
                runOnUiThread(() -> android.widget.Toast.makeText(this, m, android.widget.Toast.LENGTH_LONG).show());
            }, "ovoz-install").start();
        } else if (found != null && Updater.isNewer(this, found)) {
            downloadUpdate();
        } else {
            checkUpdate();
        }
    }

    private void refresh() {
        if (micBtn == null) {
            return;
        }
        refreshUpdate();
        mark(micBtn, micGranted(), "Ruxsat berish", "✓ Berilgan");
        mark(enableBtn, enabled(), "Sozlamalarni ochish", "✓ Yoqilgan");
        mark(chooseBtn, selected(), "Tanlash", "✓ Tanlangan");
        mark(photosBtn, photosGranted(), "Ruxsat berish", "✓ Berilgan");
        mark(fixBtn, getSharedPreferences(KeyboardService.PREFS, MODE_PRIVATE)
                .getBoolean(KeyboardService.KEY_AUTOFIX, true), "Yoqish", "✓ Yoqilgan (o‘chirish uchun bosing)");
        mark(smsBtn, checkSelfPermission(Manifest.permission.RECEIVE_SMS) == PackageManager.PERMISSION_GRANTED,
                "Ruxsat berish", "✓ Berilgan");
    }

    private boolean micGranted() {
        return checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED;
    }

    private static String photosPermission() {
        return android.os.Build.VERSION.SDK_INT >= 33 ? Manifest.permission.READ_MEDIA_IMAGES
                : Manifest.permission.READ_EXTERNAL_STORAGE;
    }

    private boolean photosGranted() {
        return checkSelfPermission(photosPermission()) == PackageManager.PERMISSION_GRANTED;
    }

    private boolean enabled() {
        InputMethodManager imm = (InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
        List<InputMethodInfo> list = imm.getEnabledInputMethodList();
        for (InputMethodInfo i : list) {
            if (i.getPackageName().equals(getPackageName())) {
                return true;
            }
        }
        return false;
    }

    private boolean selected() {
        String id = Settings.Secure.getString(getContentResolver(), Settings.Secure.DEFAULT_INPUT_METHOD);
        return id != null && id.startsWith(getPackageName() + "/");
    }

    // ---- views ----------------------------------------------------------------

    private View step(String title, String body, Button action) {
        LinearLayout c = card();
        c.addView(text(title, 17, TEXT));
        TextView b = text(body, 14, MUTED);
        b.setPadding(0, dp(4), 0, dp(10));
        c.addView(b);
        c.addView(action, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(48)));
        return c;
    }

    private LinearLayout card() {
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        c.setPadding(dp(16), dp(14), dp(16), dp(16));
        c.setBackground(round(CARD, dp(16)));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(0, 0, 0, dp(12));
        c.setLayoutParams(lp);
        return c;
    }

    private Button button(View.OnClickListener l) {
        Button b = new Button(this);
        b.setAllCaps(false);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        b.setOnClickListener(l);
        return b;
    }

    private void mark(Button b, boolean done, String todo, String doneText) {
        b.setText(done ? doneText : todo);
        b.setTextColor(0xFFFFFFFF);
        b.setBackground(round(done ? OK : ACCENT, dp(12)));
    }

    private TextView text(String s, int sp, int color) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        t.setTextColor(color);
        return t;
    }

    private static GradientDrawable round(int color, int r) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(r);
        return d;
    }

    private int dp(float v) {
        return Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v,
                getResources().getDisplayMetrics()));
    }
}
