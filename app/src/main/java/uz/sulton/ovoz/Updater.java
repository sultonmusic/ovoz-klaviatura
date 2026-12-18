package uz.sulton.ovoz;

import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.content.pm.PackageInstaller;
import android.net.ConnectivityManager;
import android.net.Uri;
import android.os.Build;
import android.provider.Settings;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;

/**
 * Updates from the GitHub Releases page: finds a newer build, downloads it (on its own over Wi-Fi) and hands
 * it to Android's installer. Android does not let an ordinary app install silently, so the person
 * confirms once; the installer then replaces the keyboard.
 */
final class Updater {
    private static final String API = "https://api.github.com/repos/sultonmusic/ovoz-klaviatura/releases/latest";
    static final String ACTION_RESULT = "uz.sulton.ovoz.INSTALL_RESULT";
    private static final String P_CHECKED = "upd_checked";
    private static final String P_READY = "upd_ready";
    private static final long CHECK_EVERY_MS = 6 * 60 * 60 * 1000L;

    private static volatile boolean busy;

    private Updater() {
    }

    static final class Info {
        int n;
        String tag;
        String url;
        long size;
    }

    interface Progress {
        void on(int percent);
    }

    private static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences(KeyboardService.PREFS, Context.MODE_PRIVATE);
    }

    /** The release number of the installed build (the CI sets versionCode = 1000 + release number). */
    static int installed(Context c) {
        try {
            PackageInfo pi = c.getPackageManager().getPackageInfo(c.getPackageName(), 0);
            long code = Build.VERSION.SDK_INT >= 28 ? pi.getLongVersionCode() : pi.versionCode;
            return code >= 1000 ? (int) (code - 1000) : 0;
        } catch (Exception e) {
            return 0;
        }
    }

    static File file(Context c) {
        return new File(new File(c.getCacheDir(), "update"), "OvozKlaviatura.apk");
    }

    /** The newest release on GitHub, or null when it could not be read. */
    static Info latest() {
        try {
            HttpURLConnection h = (HttpURLConnection) new URL(API).openConnection();
            h.setRequestProperty("Accept", "application/vnd.github+json");
            h.setRequestProperty("User-Agent", "OvozKlaviatura");
            h.setConnectTimeout(10_000);
            h.setReadTimeout(15_000);
            if (h.getResponseCode() != 200) {
                return null;
            }
            StringBuilder b = new StringBuilder();
            try (InputStream in = h.getInputStream()) {
                byte[] buf = new byte[8192];
                int n;
                while ((n = in.read(buf)) > 0) {
                    b.append(new String(buf, 0, n, "UTF-8"));
                }
            }
            JSONObject o = new JSONObject(b.toString());
            Info i = new Info();
            i.tag = o.getString("tag_name");
            String num = i.tag.substring(i.tag.lastIndexOf('.') + 1);
            i.n = Integer.parseInt(num.replaceAll("\\D", ""));
            JSONArray assets = o.getJSONArray("assets");
            for (int k = 0; k < assets.length(); k++) {
                JSONObject a = assets.getJSONObject(k);
                if (a.getString("name").endsWith(".apk")) {
                    i.url = a.getString("browser_download_url");
                    i.size = a.optLong("size");
                }
            }
            return i.url == null ? null : i;
        } catch (Exception e) {
            return null;
        }
    }

    static boolean isNewer(Context c, Info i) {
        return i != null && i.n > installed(c);
    }

    /** A newer build is downloaded and waiting to be installed. */
    static boolean ready(Context c) {
        int n = prefs(c).getInt(P_READY, 0);
        return n > installed(c) && file(c).length() > 1_000_000;
    }

    static void download(Context c, Info i, Progress p) throws IOException {
        File f = file(c);
        File dir = f.getParentFile();
        if (dir != null && !dir.isDirectory() && !dir.mkdirs()) {
            throw new IOException("papka yaratilmadi");
        }
        File tmp = new File(dir, "part");
        HttpURLConnection h = (HttpURLConnection) new URL(i.url).openConnection();
        h.setRequestProperty("User-Agent", "OvozKlaviatura");
        h.setConnectTimeout(15_000);
        h.setReadTimeout(30_000);
        long total = h.getContentLengthLong() > 0 ? h.getContentLengthLong() : i.size;
        try (InputStream in = h.getInputStream(); OutputStream out = new FileOutputStream(tmp)) {
            byte[] buf = new byte[1 << 16];
            long done = 0;
            int last = -1;
            int n;
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
                done += n;
                int pc = total > 0 ? (int) (done * 100 / total) : 0;
                if (p != null && pc != last) {
                    last = pc;
                    p.on(pc);
                }
            }
        }
        if (total > 0 && tmp.length() != total) {
            //noinspection ResultOfMethodCallIgnored
            tmp.delete();
            throw new IOException("yuklab olish uzildi");
        }
        //noinspection ResultOfMethodCallIgnored
        f.delete();
        if (!tmp.renameTo(f)) {
            throw new IOException("fayl saqlanmadi");
        }
        prefs(c).edit().putInt(P_READY, i.n).apply();
    }

    static boolean metered(Context c) {
        ConnectivityManager cm = (ConnectivityManager) c.getSystemService(Context.CONNECTIVITY_SERVICE);
        return cm == null || cm.isActiveNetworkMetered();
    }

    /**
     * Runs in the background about every six hours: looks for a newer build and, when the phone is on
     * Wi-Fi (not mobile data), downloads it. {@code changed} runs afterwards (on a worker thread).
     */
    static void autoCheck(Context ctx, Runnable changed) {
        final Context c = ctx.getApplicationContext();
        long now = System.currentTimeMillis();
        if (busy || now - prefs(c).getLong(P_CHECKED, 0) < CHECK_EVERY_MS || ready(c)) {
            return;
        }
        busy = true;
        new Thread(() -> {
            try {
                Info i = latest();
                if (i != null) {
                    prefs(c).edit().putLong(P_CHECKED, System.currentTimeMillis()).apply();
                    if (isNewer(c, i) && !metered(c)) {
                        download(c, i, null);
                        if (changed != null) {
                            changed.run();
                        }
                    }
                }
            } catch (Exception ignored) {
                // try again next time
            } finally {
                busy = false;
            }
        }, "ovoz-update").start();
    }

    /** Opens Android's "install unknown apps" page for this app. */
    static void askPermission(Context c) {
        Intent in = new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + c.getPackageName()));
        in.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        c.startActivity(in);
    }

    /** Hands the downloaded file to the installer; false when the permission still has to be given. */
    static boolean install(Context c) throws IOException {
        if (!c.getPackageManager().canRequestPackageInstalls()) {
            askPermission(c);
            return false;
        }
        File f = file(c);
        PackageInstaller pi = c.getPackageManager().getPackageInstaller();
        PackageInstaller.SessionParams sp = new PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL);
        if (Build.VERSION.SDK_INT >= 31) {
            // lets Android skip the question when it is allowed to (a later update of an app this one installed)
            sp.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED);
        }
        int id = pi.createSession(sp);
        try (PackageInstaller.Session s = pi.openSession(id)) {
            try (InputStream in = new FileInputStream(f); OutputStream out = s.openWrite("ovoz", 0, f.length())) {
                byte[] buf = new byte[1 << 16];
                int n;
                while ((n = in.read(buf)) > 0) {
                    out.write(buf, 0, n);
                }
                s.fsync(out);
            }
            Intent result = new Intent(c, InstallReceiver.class).setAction(ACTION_RESULT);
            PendingIntent pend = PendingIntent.getBroadcast(c, id, result,
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_MUTABLE);
            s.commit(pend.getIntentSender());
        }
        return true;
    }
}
