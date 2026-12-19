package uz.sulton.ovoz;

import android.content.Context;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;

import java.io.File;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Live dictation. Every engine call runs on one thread ("tinyasr"), as the C
 * API requires; the microphone is read on its own thread and each 100 ms chunk
 * is handed over. Results come back on the main thread.
 *
 * The last pack stays loaded between sessions so the next start is instant.
 */
public final class Recognizer {

    private static final String TAG = "ovoz";
    private static final int MAX_PENDING = 30;           // 3 s of audio
    private static final long SILENCE_AFTER_TEXT_MS = 4000;
    private static final long SILENCE_NO_TEXT_MS = 9000;
    private static final long MAX_MS = 5 * 60_000;

    public interface Listener {
        /** The pack is being unpacked or loaded (first use can take a few seconds). */
        void onLoading();

        /** The microphone is open. */
        void onListening();

        /** committed: final words so far; partial: words that may still change. */
        void onText(String committed, String partial);

        /** 0..1 */
        void onLevel(float level);

        /** The whole session's text (may be empty). */
        void onFinal(String text);

        void onError(String message);
    }

    private static Recognizer instance;

    public static synchronized Recognizer get() {
        if (instance == null) {
            instance = new Recognizer();
        }
        return instance;
    }

    private final Handler engine;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final AtomicInteger pending = new AtomicInteger();

    // Engine-thread state.
    private long models;
    private String loadedPack;
    private long session;
    private final StringBuilder committed = new StringBuilder();
    private String partial = "";
    private long started;
    private long lastActivity;
    private boolean anyText;

    // Shared state.
    private volatile MicCapture mic;
    private volatile Listener listener;
    private volatile int generation;

    private Recognizer() {
        HandlerThread t = new HandlerThread("tinyasr");
        t.start();
        engine = new Handler(t.getLooper());
    }

    public boolean isRunning() {
        return mic != null;
    }

    /** Starts listening in {@code lang}. Call on the main thread. */
    public void start(Context context, Lang lang, Listener l) {
        if (mic != null) {
            return;
        }
        final Context app = context.getApplicationContext();
        final int gen = ++generation;
        listener = l;
        final MicCapture m = new MicCapture();
        mic = m;
        engine.post(() -> {
            try {
                File pack = Store.file(app, lang.pack);
                if (!Store.ready(app) || models == 0 || !pack.getAbsolutePath().equals(loadedPack)) {
                    post(gen, x -> x.onLoading());
                }
                Store.prepare(app);
                ensure(pack.getAbsolutePath(), Store.file(app, Store.VAD).getAbsolutePath());
                if (models == 0) {
                    throw new IllegalStateException("modelni yuklab bo‘lmadi");
                }
                freeSession();
                session = TinyAsr.nativeSessionNew(models, lang.code, lang.code, 0);
                if (session == 0) {
                    throw new IllegalStateException("sessiya ochilmadi");
                }
                committed.setLength(0);
                partial = "";
                anyText = false;
                started = SystemClock.elapsedRealtime();
                lastActivity = started;
                pending.set(0);
                if (gen != generation || mic != m) {
                    freeSession();
                    return;
                }
                m.start((pcm, length, level) -> {
                    if (pending.get() > MAX_PENDING) {
                        return; // the recognizer fell behind: drop this chunk
                    }
                    final float[] f = pcm16ToFloat(pcm, length);
                    pending.incrementAndGet();
                    engine.post(() -> {
                        pending.decrementAndGet();
                        push(gen, f);
                    });
                    post(gen, x -> x.onLevel(level));
                });
                post(gen, Listener::onListening);
            } catch (Throwable t) {
                Log.e(TAG, "start failed", t);
                freeSession();
                stopMic(m);
                final String msg = t.getMessage() == null ? t.toString() : t.getMessage();
                main.post(() -> {
                    if (mic == m) {
                        mic = null;
                    }
                    Listener x = listener;
                    if (gen == generation && x != null) {
                        x.onError(msg);
                    }
                });
            }
        });
    }

    /** Stops and delivers the final text through onFinal. */
    public void stop() {
        final MicCapture m = mic;
        if (m == null) {
            return;
        }
        mic = null;
        final int gen = generation;
        new Thread(() -> {
            stopMic(m);
            engine.post(() -> {
                if (session == 0) {
                    post(gen, x -> x.onFinal(""));
                    return;
                }
                try {
                    apply(TinyAsr.nativeSessionFinish(session));
                } catch (Throwable t) {
                    Log.e(TAG, "finish failed", t);
                }
                String text = committed.length() > 0 ? committed.toString() : partial;
                freeSession();
                post(gen, x -> x.onFinal(text.trim()));
            });
        }, "ovoz-stop").start();
    }

    /** Stops without delivering anything. */
    public void cancel() {
        final MicCapture m = mic;
        mic = null;
        generation++;
        if (m != null) {
            new Thread(() -> {
                stopMic(m);
                engine.post(this::freeSession);
            }, "ovoz-cancel").start();
        }
    }

    // --- engine thread ---

    private void push(int gen, float[] f) {
        if (session == 0 || gen != generation) {
            return;
        }
        try {
            boolean changed = apply(TinyAsr.nativeSessionPush(session, f, f.length));
            long now = SystemClock.elapsedRealtime();
            if (changed) {
                lastActivity = now;
                final String c = committed.toString();
                final String p = partial;
                post(gen, x -> x.onText(c, p));
            }
            long quiet = now - lastActivity;
            if (now - started > MAX_MS
                    || (anyText && quiet > SILENCE_AFTER_TEXT_MS)
                    || (!anyText && quiet > SILENCE_NO_TEXT_MS)) {
                main.post(() -> {
                    if (gen == generation) {
                        stop();
                    }
                });
            }
        } catch (Throwable t) {
            Log.e(TAG, "push failed", t);
        }
    }

    private boolean apply(String json) throws Exception {
        final boolean[] changed = {false};
        // Set when words were committed and no newer "partial" followed in the same batch: the old partial
        // still holds those very words, so showing it again would repeat them ("Salom. Ishladi. Salom ishladi").
        final boolean[] stale = {false};
        Transcript.dispatch(json, new Transcript.Sink() {
            @Override
            public void commit(String text) {
                if (committed.length() > 0 && !text.startsWith("\n")) {
                    committed.append(' ');
                }
                committed.append(text);
                anyText = true;
                changed[0] = true;
                stale[0] = true;
            }

            @Override
            public void partial(String text) {
                stale[0] = false;
                if (!text.equals(partial)) {
                    partial = text;
                    if (!text.isEmpty()) {
                        anyText = true;
                    }
                    changed[0] = true;
                }
            }

            @Override
            public void language(String lang) {
                // fixed to one language: nothing to do
            }
        });
        if (stale[0] && !partial.isEmpty()) {
            partial = "";
            changed[0] = true;
        }
        return changed[0];
    }

    private void ensure(String pack, String vad) {
        if (models != 0 && pack.equals(loadedPack)) {
            return;
        }
        freeSession();
        if (models != 0) {
            TinyAsr.nativeFree(models);
            models = 0;
            loadedPack = null;
        }
        long h = TinyAsr.nativeLoadPaths(pack, vad, 0);
        if (h != 0) {
            models = h;
            loadedPack = pack;
        }
    }

    private void freeSession() {
        if (session != 0) {
            TinyAsr.nativeSessionFree(session);
            session = 0;
        }
    }

    // --- helpers ---

    private interface Call {
        void on(Listener l);
    }

    private void post(int gen, Call call) {
        main.post(() -> {
            Listener l = listener;
            if (l != null && gen == generation) {
                call.on(l);
            }
        });
    }

    private static void stopMic(MicCapture m) {
        try {
            m.stop();
        } catch (Throwable ignored) {
            // already gone
        }
    }

    private static float[] pcm16ToFloat(byte[] pcm16, int length) {
        int n = length / 2;
        float[] out = new float[n];
        for (int i = 0; i < n; i++) {
            int lo = pcm16[2 * i] & 0xff;
            int hi = pcm16[2 * i + 1];
            out[i] = (short) ((hi << 8) | lo) / 32768f;
        }
        return out;
    }
}
