package uz.sulton.ovoz;

import java.util.HashMap;
import java.util.Map;

/** The keyboard's languages: which model pack recognizes each, its letters, and long-press extras. */
public enum Lang {

    UZ_LATN("O‘zbek", "UZ", "uz.tzf", "uz-Latn", new String[][]{
            {"q", "w", "e", "r", "t", "y", "u", "i", "o", "p"},
            {"a", "s", "d", "f", "g", "h", "j", "k", "l", "ʻ"},
            {"⇧", "z", "x", "c", "v", "b", "n", "m", "⌫"}},
            "o=oʻ", "g=gʻ", "ʻ=ʼ", "s=sh", "c=ch", "n=ng"),

    UZ_CYRL("Ўзбек", "ЎЗ", "uz.tzf", "uz-Cyrl", new String[][]{
            {"й", "ц", "у", "к", "е", "н", "г", "ш", "ў", "з", "х", "ъ"},
            {"ф", "қ", "в", "а", "п", "р", "о", "л", "д", "ж", "э"},
            {"⇧", "я", "ч", "с", "м", "и", "т", "ь", "б", "ю", "ғ", "ҳ", "⌫"}},
            "е=ё"),

    TG("Тоҷикӣ", "ТҶ", "tg.tzf", "tg", new String[][]{
            {"й", "қ", "у", "к", "е", "н", "г", "ш", "ҳ", "з", "х", "ъ"},
            {"ф", "ҷ", "в", "а", "п", "р", "о", "л", "д", "ж", "э"},
            {"⇧", "я", "ч", "с", "м", "и", "ӣ", "т", "ӯ", "б", "ю", "ғ", "⌫"}},
            "е=ё"),

    RU("Русский", "RU", "en-ru-uk.tzf", "ru", new String[][]{
            {"й", "ц", "у", "к", "е", "н", "г", "ш", "щ", "з", "х"},
            {"ф", "ы", "в", "а", "п", "р", "о", "л", "д", "ж", "э"},
            {"⇧", "я", "ч", "с", "м", "и", "т", "ь", "б", "ю", "⌫"}},
            "е=ё", "ь=ъ", "х=ъ"),

    EN("English", "EN", "en-ru-uk.tzf", "en", new String[][]{
            {"q", "w", "e", "r", "t", "y", "u", "i", "o", "p"},
            {"a", "s", "d", "f", "g", "h", "j", "k", "l"},
            {"⇧", "z", "x", "c", "v", "b", "n", "m", "⌫"}});

    public static final String[][] SYMBOLS = {
            {"1", "2", "3", "4", "5", "6", "7", "8", "9", "0"},
            {"@", "#", "№", "%", "&", "-", "+", "(", ")", "/"},
            {"=", "*", "\"", "'", ":", ";", "!", "?", "_", "⌫"}};

    public static final Map<String, String> SYMBOL_ALTS = new HashMap<>();

    static {
        SYMBOL_ALTS.put("\"", "«");
        SYMBOL_ALTS.put("'", "»");
        SYMBOL_ALTS.put("-", "—");
        SYMBOL_ALTS.put("_", "…");
        SYMBOL_ALTS.put("#", "$");
        SYMBOL_ALTS.put("№", "€");
        SYMBOL_ALTS.put("%", "₽");
        SYMBOL_ALTS.put("=", "≠");
    }

    public final String label;
    public final String shortName;
    public final String pack;
    public final String code;
    public final String[][] rows;
    /** Long-press extras: explicit ones, then digits on the top row. */
    public final Map<String, String> alts = new HashMap<>();

    Lang(String label, String shortName, String pack, String code, String[][] rows, String... alts) {
        this.label = label;
        this.shortName = shortName;
        this.pack = pack;
        this.code = code;
        this.rows = rows;
        for (int i = 0; i < rows[0].length && i < 10; i++) {
            this.alts.put(rows[0][i], String.valueOf((i + 1) % 10));
        }
        for (String a : alts) {
            int eq = a.indexOf('=');
            this.alts.put(a.substring(0, eq), a.substring(eq + 1));
        }
    }

    public Lang next() {
        Lang[] all = values();
        return all[(ordinal() + 1) % all.length];
    }

    public static Lang byName(String name) {
        for (Lang l : values()) {
            if (l.name().equals(name)) {
                return l;
            }
        }
        return UZ_LATN;
    }
}
