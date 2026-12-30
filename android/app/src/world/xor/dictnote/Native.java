package world.xor.dictnote;

// JNI-обёртка движка tinyasr (libdictnote_jni.so)
public final class Native {
    static { System.loadLibrary("dictnote_jni"); }

    public static native int nativeVersion();
    public static native long nativeLoadModels(String asrPath, String vadPath, String paraPath); // throws Exception
    public static native void nativeFreeModels(long m);
    public static native void nativeSetThreads(long m, int n);
    public static native int nativePinBigCores();
    public static native String[] nativeLangs(long m);
    public static native long nativeSessionNew(long m, String lang, boolean lowCpu); // throws Exception
    public static native String nativeSessionPush(long s, float[] pcm);   // -> JSON events or null
    public static native String nativeSessionFinish(long s);
    public static native void nativeSessionFree(long s);
    public static native long nativeLidLoad(String lidPath, String vadPath); // throws Exception
    public static native String nativeLidDetect(long h, float[] audio, String candidates); // -> "code p" or null
    public static native void nativeFreeLid(long h);
    // расшифровка файлов (скользящее окно)
    public static native long nativeFileNew(long m, String lang); // throws Exception
    public static native void nativeFilePush(long f, float[] pcm);
    public static native void nativeFileFinish(long f);
    public static native String nativeFileNext(long f); // -> JSON [{text,start,end}] or null
    public static native void nativeFileFree(long f);
    // перевод (Marian/OPUS, candle)
    public static native long nativeTranslLoad(String dir); // throws Exception
    public static native String nativeTranslTranslate(long h, String text); // throws Exception
    public static native void nativeTranslFree(long h);
}
