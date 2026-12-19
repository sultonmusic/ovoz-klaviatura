package uz.sulton.ovoz;

import android.Manifest;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.ContentResolver;
import android.content.ContentUris;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.database.ContentObserver;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.provider.MediaStore;
import android.util.Size;

import org.json.JSONArray;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Clipboard history and recent screenshots. */
final class Clips {

    static final class Shot {
        final Uri uri;
        final String mime;
        final long addedMs;

        Shot(Uri uri, String mime, long addedMs) {
            this.uri = uri;
            this.mime = mime;
            this.addedMs = addedMs;
        }
    }

    private static final int MAX = 30;
    private static final String KEY = "clips";

    private final Context c;
    private final SharedPreferences prefs;
    private final List<String> items = new ArrayList<>();
    private final Runnable changed;
    private ClipboardManager cm;
    private ClipboardManager.OnPrimaryClipChangedListener listener;
    private ContentObserver observer;

    /** Newest copied text and when it was copied (0 when used up). */
    String freshText;
    long freshTextAt;
    /** Newest screenshot (null when used up). */
    Shot freshShot;

    Clips(Context c, Runnable changed) {
        this.c = c;
        this.changed = changed;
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

    void start() {
        cm = (ClipboardManager) c.getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm != null) {
            listener = this::onClip;
            cm.addPrimaryClipChangedListener(listener);
        }
        registerObserver();
    }

    private final Handler main = new Handler(Looper.getMainLooper());

    /** Watches the gallery for new screenshots; safe to call again (e.g. once the permission is granted). */
    private void registerObserver() {
        if (observer != null || !canReadImages()) {
            return;
        }
        observer = new ContentObserver(main) {
            @Override
            public void onChange(boolean selfChange) {
                main.removeCallbacks(check);
                main.postDelayed(check, 700); // let the file finish writing
            }
        };
        try {
            c.getContentResolver().registerContentObserver(
                    MediaStore.Images.Media.EXTERNAL_CONTENT_URI, true, observer);
        } catch (Exception ignored) {
            observer = null;
        }
    }

    /**
     * Called whenever the keyboard opens: starts watching if the permission came later, and picks up a
     * screenshot taken while the keyboard was closed (the observer may have missed it).
     */
    void refresh() {
        registerObserver();
        checkShots();
    }

    void stop() {
        if (cm != null && listener != null) {
            cm.removePrimaryClipChangedListener(listener);
        }
        if (observer != null) {
            c.getContentResolver().unregisterContentObserver(observer);
            observer = null;
        }
    }

    private final Runnable check = this::checkShots;

    private void checkShots() {
        List<Shot> s = screenshots(1);
        if (!s.isEmpty() && System.currentTimeMillis() - s.get(0).addedMs < 60_000
                && (freshShot == null || !freshShot.uri.equals(s.get(0).uri))) {
            freshShot = s.get(0);
            changed.run();
        }
    }

    private void onClip() {
        try {
            ClipData d = cm.getPrimaryClip();
            if (d == null || d.getItemCount() == 0) {
                return;
            }
            CharSequence t = d.getItemAt(0).getText();
            if (t == null || t.length() == 0) {
                return;
            }
            String s = t.toString();
            add(s);
            freshText = s;
            freshTextAt = System.currentTimeMillis();
            changed.run();
        } catch (Exception ignored) {
            // clipboard not readable right now
        }
    }

    private void add(String s) {
        items.remove(s);
        items.add(0, s);
        while (items.size() > MAX) {
            items.remove(items.size() - 1);
        }
        save();
    }

    void remove(String s) {
        items.remove(s);
        save();
    }

    void clear() {
        items.clear();
        save();
    }

    List<String> items() {
        return new ArrayList<>(items);
    }

    private void save() {
        JSONArray a = new JSONArray();
        for (String s : items) {
            a.put(s);
        }
        prefs.edit().putString(KEY, a.toString()).apply();
    }

    // ---- screenshots -----------------------------------------------------------

    boolean canReadImages() {
        String p = Build.VERSION.SDK_INT >= 33 ? Manifest.permission.READ_MEDIA_IMAGES
                : Manifest.permission.READ_EXTERNAL_STORAGE;
        return c.checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED;
    }

    /** Newest screenshots first. */
    List<Shot> screenshots(int limit) {
        List<Shot> out = new ArrayList<>();
        if (!canReadImages()) {
            return out;
        }
        String[] cols = {MediaStore.Images.Media._ID, MediaStore.Images.Media.DISPLAY_NAME,
                MediaStore.Images.Media.MIME_TYPE, MediaStore.Images.Media.DATE_ADDED,
                MediaStore.Images.Media.RELATIVE_PATH};
        try (Cursor cur = c.getContentResolver().query(MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                cols, null, null, MediaStore.Images.Media.DATE_ADDED + " DESC")) {
            if (cur == null) {
                return out;
            }
            int scanned = 0;
            while (cur.moveToNext() && out.size() < limit && scanned++ < 200) {
                String name = cur.getString(1) == null ? "" : cur.getString(1);
                String path = cur.getString(4) == null ? "" : cur.getString(4);
                String both = (path + "/" + name).toLowerCase(Locale.ROOT);
                if (!both.contains("screenshot") && !both.contains("скриншот")) {
                    continue;
                }
                Uri uri = ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, cur.getLong(0));
                String mime = cur.getString(2) == null ? "image/png" : cur.getString(2);
                out.add(new Shot(uri, mime, cur.getLong(3) * 1000L));
            }
        } catch (Exception ignored) {
            // no access
        }
        return out;
    }

    Bitmap thumbnail(Uri uri, int px) {
        try {
            return c.getContentResolver().loadThumbnail(uri, new Size(px, px), null);
        } catch (Exception e) {
            return null;
        }
    }

    /** Copies the picture where the keyboard can share it; returns its share uri. */
    Uri share(Shot s) throws Exception {
        String ext = s.mime.contains("jpeg") || s.mime.contains("jpg") ? ".jpg"
                : s.mime.contains("webp") ? ".webp" : ".png";
        File dir = ShareProvider.dir(c);
        File[] old = dir.listFiles();
        if (old != null && old.length > 40) {
            for (File f : old) {
                //noinspection ResultOfMethodCallIgnored
                f.delete();
            }
        }
        File out = new File(dir, "skrinshot_" + System.currentTimeMillis() + ext);
        ContentResolver r = c.getContentResolver();
        try (InputStream in = r.openInputStream(s.uri); OutputStream os = new FileOutputStream(out)) {
            if (in == null) {
                throw new IllegalStateException("no stream");
            }
            byte[] buf = new byte[1 << 16];
            int n;
            while ((n = in.read(buf)) > 0) {
                os.write(buf, 0, n);
            }
        }
        return ShareProvider.uriFor(out);
    }
}
