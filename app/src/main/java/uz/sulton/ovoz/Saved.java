package uz.sulton.ovoz;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;

import java.util.ArrayList;
import java.util.List;

/** Texts the person chose to keep for good (unlike the clipboard history, nothing expires or is pushed out soon). */
final class Saved {
    private static final String KEY = "saved";
    private static final int MAX = 300;
    private static final int MAX_LEN = 20_000;

    private final SharedPreferences prefs;
    private final List<String> items = new ArrayList<>();

    Saved(Context c) {
        prefs = c.getSharedPreferences(KeyboardService.PREFS, Context.MODE_PRIVATE);
        try {
            JSONArray a = new JSONArray(prefs.getString(KEY, "[]"));
            for (int i = 0; i < a.length(); i++) {
                items.add(a.getString(i));
            }
        } catch (Exception ignored) {
            // start empty
        }
    }

    List<String> items() {
        return new ArrayList<>(items);
    }

    boolean has(String s) {
        return items.contains(s);
    }

    /** Saves the text (newest first); false when there was nothing to save. */
    boolean add(String s) {
        if (s == null) {
            return false;
        }
        String t = s.trim();
        if (t.isEmpty()) {
            return false;
        }
        if (t.length() > MAX_LEN) {
            t = t.substring(0, MAX_LEN);
        }
        items.remove(t);
        items.add(0, t);
        while (items.size() > MAX) {
            items.remove(items.size() - 1);
        }
        save();
        return true;
    }

    void remove(String s) {
        items.remove(s);
        save();
    }

    private void save() {
        JSONArray a = new JSONArray();
        for (String s : items) {
            a.put(s);
        }
        prefs.edit().putString(KEY, a.toString()).apply();
    }
}
