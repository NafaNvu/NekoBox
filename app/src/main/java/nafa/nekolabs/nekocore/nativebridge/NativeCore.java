package nafa.nekolabs.nekocore.nativebridge;

/** JNI facade over libbbcore.so (Rust). */
public final class NativeCore {
    public static final int ISOLATED = 0, HYBRID = 1, PASSTHROUGH = 2;
    private static boolean loaded;

    private NativeCore() {}

    public static synchronized void load() {
        if (!loaded) {
            System.loadLibrary("bbcore");
            loaded = true;
        }
    }

    public static native boolean nativeInit(String virtualRoot, String guestPkg, String hostPkg, int user, int sharedMode, String sharedSdcard);
    public static native void nativeAddPassthrough(String relPath);
    public static native void nativeAddRedirect(String from, String to);
    /** @return number of GOT slots patched */
    public static native int nativeEnable();
    public static native String nativeMapPath(String path);
}
