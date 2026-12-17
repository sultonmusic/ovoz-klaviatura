package uz.sulton.ovoz;

import android.content.Context;
import android.content.res.AssetManager;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;

/**
 * Copies the bundled model packs from assets/models to filesDir/models once,
 * because the engine reads plain files.
 */
public final class Store {

    public static final String VAD = "silero_vad.onnx";
    private static final String ASSET_DIR = "models";

    private Store() {
    }

    public static File dir(Context context) {
        File d = new File(context.getApplicationContext().getFilesDir(), ASSET_DIR);
        //noinspection ResultOfMethodCallIgnored
        d.mkdirs();
        return d;
    }

    public static File file(Context context, String name) {
        return new File(dir(context), name);
    }

    /** True when every bundled file is already in place. */
    public static boolean ready(Context context) {
        try {
            String[] names = context.getAssets().list(ASSET_DIR);
            if (names == null || names.length == 0) {
                return false;
            }
            for (String n : names) {
                File f = file(context, n);
                if (!f.isFile() || f.length() == 0 || !new File(dir(context), n + ".ok").isFile()) {
                    return false;
                }
            }
            return true;
        } catch (IOException e) {
            return false;
        }
    }

    /** Copies any missing pack. Safe to call from several threads. */
    public static synchronized void prepare(Context context) throws IOException {
        AssetManager am = context.getAssets();
        String[] names = am.list(ASSET_DIR);
        if (names == null || names.length == 0) {
            throw new IOException("ilovada model fayllari yo‘q");
        }
        for (String n : names) {
            File out = file(context, n);
            File ok = new File(dir(context), n + ".ok");
            if (out.isFile() && ok.isFile()) {
                continue;
            }
            File tmp = new File(dir(context), n + ".tmp");
            try (InputStream in = am.open(ASSET_DIR + "/" + n);
                 OutputStream os = new FileOutputStream(tmp)) {
                byte[] buf = new byte[1 << 16];
                int r;
                while ((r = in.read(buf)) > 0) {
                    os.write(buf, 0, r);
                }
            }
            if (!tmp.renameTo(out)) {
                throw new IOException("faylni saqlab bo‘lmadi: " + n);
            }
            if (!ok.createNewFile() && !ok.isFile()) {
                throw new IOException("faylni saqlab bo‘lmadi: " + n);
            }
        }
    }
}
