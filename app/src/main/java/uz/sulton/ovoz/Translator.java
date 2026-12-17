package uz.sulton.ovoz;

import android.os.Handler;
import android.os.Looper;

import org.json.JSONArray;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;

/** Online translation (Google Translate web service). Needs internet. */
final class Translator {

    interface Done {
        void ok(String text);

        void fail(String message);
    }

    /** Targets offered in the keyboard: code, short label. */
    static final String[][] TARGETS = {{"en", "EN"}, {"ru", "RU"}, {"uz", "UZ"}, {"tg", "TJ"}};

    private Translator() {
    }

    static String label(String code) {
        for (String[] t : TARGETS) {
            if (t[0].equals(code)) {
                return t[1];
            }
        }
        return code.toUpperCase(java.util.Locale.ROOT);
    }

    /** from may be "auto". Calls back on the main thread. */
    static void translate(String text, String from, String to, Done done) {
        Handler main = new Handler(Looper.getMainLooper());
        new Thread(() -> {
            try {
                String r = run(text, from, to);
                main.post(() -> done.ok(r));
            } catch (Exception e) {
                main.post(() -> done.fail("tarjima qilinmadi (internetni tekshiring)"));
            }
        }, "ovoz-translate").start();
    }

    private static String run(String text, String from, String to) throws Exception {
        String url = "https://translate.googleapis.com/translate_a/single?client=gtx&dt=t"
                + "&sl=" + URLEncoder.encode(from, "UTF-8")
                + "&tl=" + URLEncoder.encode(to, "UTF-8")
                + "&q=" + URLEncoder.encode(text, "UTF-8");
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(8000);
        c.setReadTimeout(12000);
        c.setRequestProperty("User-Agent", "Mozilla/5.0");
        try (InputStream in = c.getInputStream()) {
            ByteArrayOutputStream b = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) {
                b.write(buf, 0, n);
            }
            JSONArray root = new JSONArray(new String(b.toByteArray(), StandardCharsets.UTF_8));
            JSONArray parts = root.getJSONArray(0);
            StringBuilder out = new StringBuilder();
            for (int i = 0; i < parts.length(); i++) {
                JSONArray p = parts.optJSONArray(i);
                if (p != null && !p.isNull(0)) {
                    out.append(p.getString(0));
                }
            }
            String s = out.toString().trim();
            if (s.isEmpty()) {
                throw new IllegalStateException("empty");
            }
            return s;
        } finally {
            c.disconnect();
        }
    }
}
