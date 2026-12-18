package uz.sulton.ovoz;

import android.content.Context;
import android.util.Log;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Word suggestions for one language: completes the word being typed and
 * guesses the next one. Starts from a bundled frequency list (assets/dict)
 * and learns the words and word pairs the person actually uses.
 */
public final class Predictor {

    private static final String TAG = "ovoz";
    public static final String START = "<s>";
    private static final int USER_BOOST = 60_000;

    private static final Map<Lang, Predictor> CACHE = new HashMap<>();

    /** Returns the loaded predictor, or null while it is still loading (then calls ready on the main thread). */
    public static synchronized Predictor get(Context context, Lang lang, Runnable ready) {
        Predictor p = CACHE.get(lang);
        if (p != null) {
            return p.loaded ? p : null;
        }
        final Predictor np = new Predictor(lang);
        CACHE.put(lang, np);
        final Context app = context.getApplicationContext();
        new Thread(() -> {
            np.load(app);
            np.loaded = true;
            if (ready != null) {
                new android.os.Handler(android.os.Looper.getMainLooper()).post(ready);
            }
        }, "ovoz-dict-" + lang.name()).start();
        return null;
    }

    public static synchronized void saveAll() {
        for (Predictor p : CACHE.values()) {
            if (p.loaded) {
                p.save();
            }
        }
    }

    private final Lang lang;
    private volatile boolean loaded;

    private String[] keys = new String[0];   // normalized, sorted
    private String[] words = new String[0];  // as written
    private int[] scores = new int[0];
    private final Map<String, List<Pair>> pairs = new HashMap<>();

    // learned
    private final Map<String, Integer> userWords = new HashMap<>();
    private final Map<String, Map<String, Integer>> userPairs = new HashMap<>();
    private File userFile;
    private boolean dirty;

    private static final class Pair {
        final String word;
        final int count;

        Pair(String word, int count) {
            this.word = word;
            this.count = count;
        }
    }

    private Predictor(Lang lang) {
        this.lang = lang;
    }

    // ---- loading / saving -------------------------------------------------

    private void load(Context c) {
        ArrayList<String[]> rows = new ArrayList<>();
        try (BufferedReader r = new BufferedReader(new InputStreamReader(
                c.getAssets().open("dict/" + lang.name() + ".words"), StandardCharsets.UTF_8))) {
            String line;
            while ((line = r.readLine()) != null) {
                int t = line.indexOf('\t');
                if (t > 0) {
                    rows.add(new String[]{norm(line.substring(0, t)), line.substring(0, t), line.substring(t + 1)});
                }
            }
        } catch (IOException e) {
            Log.w(TAG, "no word list for " + lang, e);
        }
        Collections.sort(rows, (a, b) -> a[0].compareTo(b[0]));
        int n = rows.size();
        String[] k = new String[n];
        String[] w = new String[n];
        int[] s = new int[n];
        for (int i = 0; i < n; i++) {
            k[i] = rows.get(i)[0];
            w[i] = rows.get(i)[1];
            try {
                s[i] = Integer.parseInt(rows.get(i)[2].trim());
            } catch (NumberFormatException e) {
                s[i] = 1;
            }
        }
        keys = k;
        words = w;
        scores = s;

        try (BufferedReader r = new BufferedReader(new InputStreamReader(
                c.getAssets().open("dict/" + lang.name() + ".pairs"), StandardCharsets.UTF_8))) {
            String line;
            while ((line = r.readLine()) != null) {
                String[] p = line.split("\t");
                if (p.length == 3) {
                    List<Pair> l = pairs.get(p[0]);
                    if (l == null) {
                        l = new ArrayList<>(4);
                        pairs.put(p[0], l);
                    }
                    if (l.size() < 12) {
                        l.add(new Pair(p[1], Integer.parseInt(p[2])));
                    }
                }
            }
        } catch (IOException ignored) {
            // only some languages ship word pairs
        }

        userFile = new File(c.getFilesDir(), "learned-" + lang.name() + ".tsv");
        if (userFile.isFile()) {
            try (BufferedReader r = new BufferedReader(new InputStreamReader(
                    new FileInputStream(userFile), StandardCharsets.UTF_8))) {
                String line;
                while ((line = r.readLine()) != null) {
                    String[] p = line.split("\t");
                    if (p.length == 2) {
                        userWords.put(p[0], Integer.parseInt(p[1]));
                    } else if (p.length == 3) {
                        pairMap(p[0]).put(p[1], Integer.parseInt(p[2]));
                    }
                }
            } catch (Exception e) {
                Log.w(TAG, "learned words unreadable", e);
            }
        }
    }

    private synchronized void save() {
        if (!dirty || userFile == null) {
            return;
        }
        dirty = false;
        File tmp = new File(userFile.getPath() + ".tmp");
        try (Writer w = new OutputStreamWriter(new FileOutputStream(tmp), StandardCharsets.UTF_8)) {
            for (Map.Entry<String, Integer> e : userWords.entrySet()) {
                w.write(e.getKey() + "\t" + e.getValue() + "\n");
            }
            for (Map.Entry<String, Map<String, Integer>> e : userPairs.entrySet()) {
                for (Map.Entry<String, Integer> f : e.getValue().entrySet()) {
                    w.write(e.getKey() + "\t" + f.getKey() + "\t" + f.getValue() + "\n");
                }
            }
        } catch (IOException e) {
            Log.w(TAG, "could not save learned words", e);
            return;
        }
        //noinspection ResultOfMethodCallIgnored
        tmp.renameTo(userFile);
    }

    private Map<String, Integer> pairMap(String prev) {
        Map<String, Integer> m = userPairs.get(prev);
        if (m == null) {
            m = new HashMap<>();
            userPairs.put(prev, m);
        }
        return m;
    }

    // ---- learning -----------------------------------------------------------

    /** Remembers that {@code word} was written after {@code prev} (START at a sentence start, or null). */
    public synchronized void learn(String prev, String word) {
        if (word == null) {
            return;
        }
        String w = word.toLowerCase(Locale.ROOT);
        if (w.isEmpty() || w.length() > 40 || !Character.isLetter(w.charAt(0))) {
            return;
        }
        Integer c = userWords.get(w);
        userWords.put(w, c == null ? 1 : c + 1);
        if (prev != null) {
            String p = prev.equals(START) ? START : prev.toLowerCase(Locale.ROOT);
            Map<String, Integer> m = pairMap(p);
            Integer pc = m.get(w);
            m.put(w, pc == null ? 1 : pc + 1);
        }
        dirty = true;
    }

    /** Learns every word of a dictated or pasted text. */
    public void learnText(String text) {
        String prev = START;
        StringBuilder cur = new StringBuilder();
        for (int i = 0; i <= text.length(); i++) {
            char ch = i < text.length() ? text.charAt(i) : ' ';
            if (isWordChar(ch)) {
                cur.append(ch);
                continue;
            }
            if (cur.length() > 0) {
                learn(prev, cur.toString());
                prev = cur.toString();
                cur.setLength(0);
            }
            if (ch == '.' || ch == '!' || ch == '?' || ch == '\n') {
                prev = START;
            }
        }
    }

    // ---- suggestions ----------------------------------------------------------

    /** Up to n words starting with {@code prefix}, best first, cased like the prefix. */
    public synchronized List<String> complete(String prefix, String prev, int n) {
        String key = norm(prefix);
        Map<String, Integer> score = new HashMap<>();
        Map<String, String> shown = new HashMap<>();
        Map<String, Integer> next = nextCounts(prev);

        int lo = lowerBound(key);
        for (int i = lo, seen = 0; i < keys.length && seen < 20000; i++, seen++) {
            if (!keys[i].startsWith(key)) {
                break;
            }
            int s = scores[i];
            Integer u = userWords.get(words[i]);
            if (u != null) {
                s += USER_BOOST * Math.min(u, 20);
            }
            Integer b = next.get(words[i]);
            if (b != null) {
                s += 200_000 + b * 2_000;
            }
            if (keys[i].length() == key.length()) {
                s += 50_000; // the exact word typed so far
            }
            put(score, shown, keys[i], words[i], s);
        }
        for (Map.Entry<String, Integer> e : userWords.entrySet()) {
            String k = norm(e.getKey());
            // a word that is not in the list shows up once it was written twice
            if (k.startsWith(key) && !score.containsKey(k) && e.getValue() >= 2) {
                Integer b = next.get(e.getKey());
                put(score, shown, k, e.getKey(),
                        USER_BOOST * Math.min(e.getValue(), 20) + (b == null ? 0 : 200_000 + b * 2_000));
            }
        }
        List<String> best = top(score, n);
        List<String> out = new ArrayList<>(best.size());
        for (String k : best) {
            out.add(matchCase(shown.get(k), prefix));
        }
        return out;
    }

    // ---- cleaning what the recognizer wrote -----------------------------------------

    private static String turkish(String w) {
        StringBuilder b = new StringBuilder(w.length() + 4);
        for (int i = 0; i < w.length(); i++) {
            char c = w.charAt(i);
            switch (c) {
                case 'ş': b.append("sh"); break;
                case 'Ş': b.append("Sh"); break;
                case 'ç': b.append("ch"); break;
                case 'Ç': b.append("Ch"); break;
                case 'ı': b.append('i'); break;
                case 'İ': b.append('I'); break;
                case 'ö': b.append("o\u02bb"); break;
                case 'Ö': b.append("O\u02bb"); break;
                case 'ü': b.append('u'); break;
                case 'Ü': b.append('U'); break;
                case 'ğ': b.append("g\u02bb"); break;
                case 'Ğ': b.append("G\u02bb"); break;
                case 'ä': b.append('a'); break;
                default: b.append(c);
            }
        }
        return b.toString();
    }

    /** The letter that sounds like c to the recognizer (p/b, t/d, k/q, x/h), or 0. */
    private static char soundAlike(char c) {
        switch (c) {
            case 'p': return 'b';
            case 'b': return 'p';
            case 't': return 'd';
            case 'd': return 't';
            case 'k': return 'q';
            case 'q': return 'k';
            case 'x': return 'h';
            case 'h': return 'x';
            default: return 0;
        }
    }

    /**
     * Fixes the usual slips of the Uzbek recognizer in a text, word by word, leaving punctuation and capitals:
     * Turkish look-alike letters (ö ş ç ğ ı), a missing o' / g' (ozim → oʻzim) and a sound-alike letter
     * (kitop → kitob, rahmad → rahmat), the last two only when the word is not in the list and one change
     * gives a common word. Only for Latin Uzbek.
     */
    public synchronized String cleanAsr(String text) {
        if (!loaded || lang != Lang.UZ_LATN || text == null || text.isEmpty()) {
            return text;
        }
        StringBuilder out = new StringBuilder(text.length() + 8);
        int n = text.length();
        int i = 0;
        while (i < n) {
            char c = text.charAt(i);
            if (Character.isLetter(c) || isApostrophe(c)) {
                int j = i;
                while (j < n && (Character.isLetter(text.charAt(j)) || isApostrophe(text.charAt(j)))) {
                    j++;
                }
                out.append(cleanWord(text.substring(i, j)));
                i = j;
            } else {
                out.append(c);
                i++;
            }
        }
        return out.toString();
    }

    private String cleanWord(String w) {
        String t = turkish(w);
        String k = norm(t);
        if (k.length() < 3 || exact(k) >= 0) {
            return t;
        }
        // a missing o' / g'
        List<Integer> pos = new ArrayList<>();
        for (int i = 0; i < k.length() && pos.size() < 6; i++) {
            char c = k.charAt(i);
            if ((c == 'o' || c == 'g') && (i + 1 == k.length() || k.charAt(i + 1) != '\'')) {
                pos.add(i + 1);
            }
        }
        int best = -1;
        for (int a = 0; a < pos.size(); a++) {
            best = pickBetter(best, withApostrophes(k, pos.get(a), -1));
            for (int b = a + 1; b < pos.size(); b++) {
                best = pickBetter(best, withApostrophes(k, pos.get(a), pos.get(b)));
            }
        }
        if (best >= 0) {
            return matchCase(words[best], t);
        }
        // one sound-alike letter in a word that is not known
        if (k.length() >= 4) {
            for (int i = 0; i < k.length(); i++) {
                char alt = soundAlike(k.charAt(i));
                if (alt != 0) {
                    String v = k.substring(0, i) + alt + k.substring(i + 1);
                    int idx = exact(v);
                    if (idx >= 0 && scores[idx] >= 500 && (best < 0 || scores[idx] > scores[best])) {
                        best = idx;
                    }
                }
            }
            if (best >= 0) {
                return matchCase(words[best], t);
            }
        }
        return t;
    }

    private static String withApostrophes(String k, int p1, int p2) {
        StringBuilder b = new StringBuilder(k);
        if (p2 >= 0) {
            b.insert(p2, '\'');
        }
        b.insert(p1, '\'');
        return b.toString();
    }

    private int pickBetter(int best, String variant) {
        int idx = exact(variant);
        return idx >= 0 && (best < 0 || scores[idx] > scores[best]) ? idx : best;
    }

    // ---- autocorrect --------------------------------------------------------

    private String alphabetCache;

    /** Letters of this language's keyboard (apostrophes as '), used to try one-letter fixes. */
    private String alphabet() {
        if (alphabetCache == null) {
            StringBuilder b = new StringBuilder();
            for (String[] row : lang.rows) {
                for (String k : row) {
                    for (int i = 0; i < k.length(); i++) {
                        char c = k.charAt(i);
                        char d;
                        if (isApostrophe(c)) {
                            d = '\'';
                        } else if (Character.isLetter(c)) {
                            d = Character.toLowerCase(c);
                        } else {
                            continue;
                        }
                        if (b.indexOf(String.valueOf(d)) < 0) {
                            b.append(d);
                        }
                    }
                }
            }
            alphabetCache = b.toString();
        }
        return alphabetCache;
    }

    private int exact(String key) {
        int i = lowerBound(key);
        return i < keys.length && keys[i].equals(key) ? i : -1;
    }

    /**
     * The word the person most likely meant by {@code typed} (a wrong letter, a missing or extra letter,
     * two letters swapped), or null when the word looks right or nothing close is known. Careful on
     * purpose: unknown words stay as they are unless one common word is a single slip away.
     */
    public synchronized String correct(String typed, String prev) {
        if (!loaded || typed == null) {
            return null;
        }
        String key = norm(typed);
        int n = key.length();
        if (n < 4 || n > 9) {
            return null; // long words are often valid forms that the list does not have
        }
        for (int i = 0; i < n; i++) {
            char c = key.charAt(i);
            if (!Character.isLetter(c) && c != '\'') {
                return null;
            }
        }
        if (exact(key) >= 0 || userWords.containsKey(typed.toLowerCase(Locale.ROOT))) {
            return null;
        }
        Map<String, Integer> next = nextCounts(prev);
        String al = alphabet();
        List<String> vars = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            vars.add(key.substring(0, i) + key.substring(i + 1)); // extra letter
            if (i < n - 1) {
                vars.add(key.substring(0, i) + key.charAt(i + 1) + key.charAt(i) + key.substring(i + 2)); // swapped
            }
            for (int j = 0; j < al.length(); j++) {
                if (al.charAt(j) != key.charAt(i)) {
                    vars.add(key.substring(0, i) + al.charAt(j) + key.substring(i + 1)); // wrong letter
                }
            }
        }
        for (int i = 0; i <= n; i++) {
            for (int j = 0; j < al.length(); j++) {
                vars.add(key.substring(0, i) + al.charAt(j) + key.substring(i)); // missing letter
            }
        }
        long best = -1;
        int bestIdx = -1;
        for (String v : vars) {
            if (v.length() < 3 || v.equals(key)) {
                continue;
            }
            int idx = exact(v);
            if (idx < 0 || scores[idx] < 150) {
                continue;
            }
            long sc = scores[idx];
            Integer u = userWords.get(words[idx]);
            if (u != null) {
                sc += (long) USER_BOOST * Math.min(u, 20);
            }
            Integer b = next.get(words[idx]);
            if (b != null) {
                sc += 200_000 + b * 2_000L;
            }
            if (sc > best) {
                best = sc;
                bestIdx = idx;
            }
        }
        return bestIdx < 0 ? null : matchCase(words[bestIdx], typed);
    }

    /** Up to n likely next words after {@code prev}. */
    public synchronized List<String> predict(String prev, boolean capitalize, int n) {
        Map<String, Integer> next = nextCounts(prev);
        List<String> best = top(next, n);
        if (best.isEmpty() && START.equals(prev)) {
            for (int i = 0; i < Math.min(n, 3); i++) {
                String w = mostFrequent(i);
                if (w != null) {
                    best.add(w);
                }
            }
        }
        List<String> out = new ArrayList<>(best.size());
        for (String w : best) {
            out.add(capitalize ? capitalizeFirst(w) : w);
        }
        return out;
    }

    private Map<String, Integer> nextCounts(String prev) {
        Map<String, Integer> m = new HashMap<>();
        if (prev == null) {
            return m;
        }
        String p = prev.equals(START) ? START : prev.toLowerCase(Locale.ROOT);
        List<Pair> l = pairs.get(p);
        if (l != null) {
            for (Pair x : l) {
                m.put(x.word, x.count);
            }
        }
        Map<String, Integer> u = userPairs.get(p);
        if (u != null) {
            for (Map.Entry<String, Integer> e : u.entrySet()) {
                Integer c = m.get(e.getKey());
                m.put(e.getKey(), (c == null ? 0 : c) + 40 * e.getValue());
            }
        }
        return m;
    }

    private String[] frequent;

    private String mostFrequent(int i) {
        if (frequent == null) {
            Integer[] idx = new Integer[words.length];
            for (int j = 0; j < idx.length; j++) {
                idx[j] = j;
            }
            Arrays.sort(idx, (a, b) -> scores[b] - scores[a]);
            frequent = new String[Math.min(5, idx.length)];
            for (int j = 0; j < frequent.length; j++) {
                frequent[j] = words[idx[j]];
            }
        }
        return i < frequent.length ? frequent[i] : null;
    }

    // ---- helpers ------------------------------------------------------------------

    private static void put(Map<String, Integer> score, Map<String, String> shown, String k, String w, int s) {
        Integer old = score.get(k);
        if (old == null || old < s) {
            score.put(k, s);
            shown.put(k, w);
        }
    }

    private static List<String> top(Map<String, Integer> m, int n) {
        List<Map.Entry<String, Integer>> l = new ArrayList<>(m.entrySet());
        Collections.sort(l, (a, b) -> b.getValue() - a.getValue());
        List<String> out = new ArrayList<>(n);
        for (int i = 0; i < l.size() && out.size() < n; i++) {
            out.add(l.get(i).getKey());
        }
        return out;
    }

    private int lowerBound(String key) {
        int lo = 0;
        int hi = keys.length;
        while (lo < hi) {
            int mid = (lo + hi) >>> 1;
            if (keys[mid].compareTo(key) < 0) {
                lo = mid + 1;
            } else {
                hi = mid;
            }
        }
        return lo;
    }

    /** Lower case, every apostrophe-like mark the same. */
    public static String norm(String s) {
        StringBuilder b = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (isApostrophe(c)) {
                b.append('\'');
            } else {
                b.append(Character.toLowerCase(c));
            }
        }
        return b.toString();
    }

    public static boolean isApostrophe(char c) {
        return c == '\'' || c == '\u2018' || c == '\u2019' || c == '\u02bb' || c == '\u02bc' || c == '`';
    }

    public static boolean isWordChar(char c) {
        return Character.isLetter(c) || isApostrophe(c);
    }

    private static String matchCase(String w, String typed) {
        if (typed.isEmpty() || !Character.isUpperCase(typed.charAt(0))) {
            return w;
        }
        boolean allCaps = typed.length() > 1;
        for (int i = 0; i < typed.length(); i++) {
            char c = typed.charAt(i);
            if (Character.isLetter(c) && !Character.isUpperCase(c)) {
                allCaps = false;
                break;
            }
        }
        return allCaps ? w.toUpperCase(Locale.ROOT) : capitalizeFirst(w);
    }

    static String capitalizeFirst(String w) {
        if (w.isEmpty()) {
            return w;
        }
        return w.substring(0, 1).toUpperCase(Locale.ROOT) + w.substring(1);
    }
}
