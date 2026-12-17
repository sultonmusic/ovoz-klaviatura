package uz.sulton.ovoz;

/** The keyboard's languages: which model pack recognizes each and which letters it types. */
public enum Lang {

    UZ_LATN("O‘zbek", "uz.tzf", "uz-Latn", new String[][]{
            {"oʻ", "gʻ", "sh", "ch", "ng", "ʼ"},
            {"q", "w", "e", "r", "t", "y", "u", "i", "o", "p"},
            {"a", "s", "d", "f", "g", "h", "j", "k", "l"},
            {"⇧", "z", "x", "c", "v", "b", "n", "m", "⌫"}}),

    UZ_CYRL("Ўзбек", "uz.tzf", "uz-Cyrl", new String[][]{
            {"й", "ц", "у", "к", "е", "н", "г", "ш", "ў", "з", "х", "ъ"},
            {"ф", "қ", "в", "а", "п", "р", "о", "л", "д", "ж", "э", "ё"},
            {"⇧", "я", "ч", "с", "м", "и", "т", "ь", "б", "ю", "ғ", "ҳ", "⌫"}}),

    TG("Тоҷикӣ", "tg.tzf", "tg", new String[][]{
            {"й", "қ", "у", "к", "е", "н", "г", "ш", "ҳ", "з", "х", "ъ"},
            {"ф", "ҷ", "в", "а", "п", "р", "о", "л", "д", "ж", "э", "ё"},
            {"⇧", "я", "ч", "с", "м", "и", "ӣ", "т", "ӯ", "б", "ю", "ғ", "⌫"}}),

    RU("Русский", "en-ru-uk.tzf", "ru", new String[][]{
            {"й", "ц", "у", "к", "е", "н", "г", "ш", "щ", "з", "х", "ъ"},
            {"ф", "ы", "в", "а", "п", "р", "о", "л", "д", "ж", "э", "ё"},
            {"⇧", "я", "ч", "с", "м", "и", "т", "ь", "б", "ю", "⌫"}}),

    EN("English", "en-ru-uk.tzf", "en", new String[][]{
            {"q", "w", "e", "r", "t", "y", "u", "i", "o", "p"},
            {"a", "s", "d", "f", "g", "h", "j", "k", "l"},
            {"⇧", "z", "x", "c", "v", "b", "n", "m", "⌫"}});

    public static final String[][] SYMBOLS = {
            {"1", "2", "3", "4", "5", "6", "7", "8", "9", "0"},
            {"@", "#", "№", "%", "&", "-", "+", "(", ")", "/"},
            {"*", "\"", "'", ":", ";", "!", "?", "_", "="},
            {"«", "»", "—", "…", "$", "€", "₽", "⌫"}};

    public final String label;
    public final String pack;
    public final String code;
    public final String[][] rows;

    Lang(String label, String pack, String code, String[][] rows) {
        this.label = label;
        this.pack = pack;
        this.code = code;
        this.rows = rows;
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
