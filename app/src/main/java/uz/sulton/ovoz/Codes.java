package uz.sulton.ovoz;

import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** The newest verification code that arrived by SMS. Kept in memory only, for a few minutes. */
final class Codes {
    static final long FRESH_MS = 5 * 60_000L;

    private static final String[] WORDS = {"kod", "code", "tasdiq", "parol", "password", "otp", "pin", "verif",
            "код", "пароль", "подтвержд", "kirish", "login", "sms", "ishonch", "tekshir"};
    /** 4–8 digits, or 3+3 with a dash/space (123-456); not part of a longer number or a +phone. */
    private static final Pattern NUMBER = Pattern.compile("(?<![\\d+])(\\d{3}[- ]\\d{3}|\\d{4,8})(?!\\d)");

    private static volatile String code;
    private static volatile long at;
    private static volatile boolean used;
    /** Called (on the main thread) when a new code arrives. */
    static volatile Runnable listener;

    private Codes() {
    }

    /** The code in an SMS text, or null when the text does not look like a verification message. */
    static String extract(String body) {
        if (body == null) {
            return null;
        }
        String low = body.toLowerCase(Locale.ROOT);
        boolean keyword = false;
        for (String w : WORDS) {
            if (low.contains(w)) {
                keyword = true;
                break;
            }
        }
        if (!keyword) {
            return null;
        }
        Matcher m = NUMBER.matcher(body);
        while (m.find()) {
            String digits = m.group(1).replaceAll("\\D", "");
            if (digits.length() >= 4 && digits.length() <= 8) {
                return digits;
            }
        }
        return null;
    }

    static void offer(String c) {
        code = c;
        at = System.currentTimeMillis();
        used = false;
        Runnable l = listener;
        if (l != null) {
            l.run();
        }
    }

    /** A code that came in the last few minutes and was not used yet, else null. */
    static String fresh() {
        String c = code;
        if (c == null || used || System.currentTimeMillis() - at > FRESH_MS) {
            return null;
        }
        return c;
    }

    static void markUsed() {
        used = true;
    }
}
