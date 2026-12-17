package uz.sulton.ovoz;

/**
 * JNI bindings of the tinyasr C API (https://github.com/dkaraush/tinyasr,
 * GPL-3.0-or-later), built into libtinyasr_jni.so.
 *
 * Every call for one models object must come from the same thread while a
 * session of it is running; {@link Recognizer} owns that thread.
 */
public final class TinyAsr {

    static {
        System.loadLibrary("tinyasr_jni");
    }

    private TinyAsr() {
    }

    public static native int nativeVersion();

    /** Loads a .tzf pack and silero_vad.onnx from files; 0 on failure. threads 0 = auto. */
    public static native long nativeLoadPaths(String modelPath, String vadPath, int threads);

    public static native void nativeFree(long models);

    public static native int nativeLangCount(long models);

    public static native String nativeLang(long models, int index);

    public static native long nativeSessionNew(long models, String langs, String startLang, int beam);

    /** Events as a JSON array. */
    public static native String nativeSessionPush(long session, float[] pcm, int n);

    public static native String nativeSessionFinish(long session);

    public static native void nativeSessionFree(long session);
}
