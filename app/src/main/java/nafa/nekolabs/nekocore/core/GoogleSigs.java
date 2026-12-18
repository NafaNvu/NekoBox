package nafa.nekolabs.nekocore.core;

import android.content.Context;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.Signature;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;

/**
 * microG is signed with its own key, but apps verify that "com.google.android.gms" carries
 * Google's signature. If the phone has the real Google packages we remember their signatures
 * (main process only) and show them for microG inside the sandbox.
 */
public final class GoogleSigs {
    public static final String[] PKGS = {"com.google.android.gms", "com.google.android.gsf", "com.android.vending"};
    private GoogleSigs() {}

    public static boolean isGoogle(String pkg) {
        for (String p : PKGS) if (p.equals(pkg)) return true;
        return false;
    }

    /** Call from the UI process; the stub processes only read the saved files. */
    @SuppressWarnings("deprecation")
    public static void capture(Context c) {
        File dir = new File(c.getFilesDir(), "gsig");
        dir.mkdirs();
        for (String pkg : PKGS) {
            try {
                PackageInfo pi = c.getPackageManager().getPackageInfo(pkg, PackageManager.GET_SIGNATURES);
                if (pi.signatures == null || pi.signatures.length == 0) continue;
                try (FileOutputStream o = new FileOutputStream(new File(dir, pkg + ".sig"))) { o.write(pi.signatures[0].toByteArray()); }
            } catch (Exception ignored) {}
        }
    }

    public static boolean has(Context c, String pkg) { return new File(new File(c.getFilesDir(), "gsig"), pkg + ".sig").isFile(); }

    public static Signature[] load(Context c, String pkg) {
        File f = new File(new File(c.getFilesDir(), "gsig"), pkg + ".sig");
        if (!f.isFile()) return null;
        try (FileInputStream in = new FileInputStream(f)) {
            byte[] b = new byte[(int) f.length()];
            int n = 0;
            while (n < b.length) { int r = in.read(b, n, b.length - n); if (r < 0) break; n += r; }
            return new Signature[]{new Signature(b)};
        } catch (Exception e) { return null; }
    }
}
