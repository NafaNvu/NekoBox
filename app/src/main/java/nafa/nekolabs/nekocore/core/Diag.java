package nafa.nekolabs.nekocore.core;

import android.os.Process;
import android.util.Log;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileWriter;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/** Tiny file logger shared by every process, so crashes can be read inside the app (Log screen). */
public final class Diag {
    private static final long MAX = 200_000;
    private Diag() {}

    private static File file() { return new File(BoxCore.get().context().getFilesDir(), "neko.log"); }

    public static synchronized void log(String tag, String msg, Throwable t) {
        try {
            File f = file();
            if (f.length() > MAX) f.delete();
            try (FileWriter w = new FileWriter(f, true)) {
                w.write(new SimpleDateFormat("MM-dd HH:mm:ss", Locale.US).format(new Date())
                        + " pid=" + Process.myPid() + " [" + tag + "] " + msg + "\n");
                if (t != null) {
                    StringWriter sw = new StringWriter();
                    t.printStackTrace(new PrintWriter(sw));
                    w.write(sw.toString());
                }
            }
        } catch (Throwable ignored) {}
    }

    public static void e(String tag, String msg, Throwable t) {
        Log.e(tag, msg, t);
        log(tag, msg, t);
    }

    public static void i(String tag, String msg) {
        Log.i(tag, msg);
        log(tag, msg, null);
    }

    /** Records uncaught exceptions of this process, then lets the previous handler do its thing. */
    public static void installCrashHandler() {
        final Thread.UncaughtExceptionHandler prev = Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler((th, ex) -> {
            log("CRASH", "uncaught in thread " + th.getName(), ex);
            if (prev != null) prev.uncaughtException(th, ex);
        });
    }

    public static String read() {
        try {
            File f = file();
            if (!f.isFile()) return "";
            try (FileInputStream in = new FileInputStream(f)) {
                long skip = Math.max(0, f.length() - 60_000);
                in.skip(skip);
                byte[] b = new byte[(int) (f.length() - skip)];
                int n = 0;
                while (n < b.length) { int r = in.read(b, n, b.length - n); if (r < 0) break; n += r; }
                return new String(b, 0, n, "UTF-8");
            }
        } catch (Throwable t) { return "(cannot read log: " + t + ")"; }
    }

    public static void clear() { try { file().delete(); } catch (Throwable ignored) {} }
}
