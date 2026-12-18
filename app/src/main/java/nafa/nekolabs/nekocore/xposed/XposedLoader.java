package nafa.nekolabs.nekocore.xposed;

import android.app.Application;
import android.util.Log;
import nafa.nekolabs.nekocore.core.BoxCore;
import nafa.nekolabs.nekocore.core.GuestApp;
import java.io.File;
import java.util.ArrayList;
import java.util.List;
import top.canyie.pine.xposed.PineXposed;

/**
 * Loads Xposed-API modules into a guest. The hook engine is Pine (ART inline hooking), the
 * same engine the original BlackBox ships; PineXposed provides the de.robv.android.xposed API.
 */
public final class XposedLoader {
    private static final String TAG = "NEKO.Xposed";
    private final String pkg;
    private final List<File> modules;
    private boolean loaded;

    private XposedLoader(String pkg, List<File> modules) { this.pkg = pkg; this.modules = modules; }

    /** @return null when the guest has Xposed disabled or no module is enabled. */
    public static XposedLoader forApp(BoxCore core, GuestApp app) {
        if (!app.xposed()) return null;
        List<File> mods = new ArrayList<>();
        for (String[] m : core.registry().modules()) if (Boolean.parseBoolean(m[2])) mods.add(new File(m[1]));
        return mods.isEmpty() ? null : new XposedLoader(app.pkg, mods);
    }

    public synchronized void onPackageLoad(Application app) {
        if (!app.getPackageName().equals(pkg)) return; // also called for the host's own Application
        if (!loaded) {
            for (File apk : modules) {
                try { PineXposed.loadModule(apk); Log.i(TAG, "module loaded: " + apk.getName()); }
                catch (Throwable t) { Log.e(TAG, "module failed: " + apk, t); }
            }
            loaded = true;
        }
        PineXposed.onPackageLoad(pkg, app.getApplicationInfo().processName, app.getApplicationInfo(), true, app.getClassLoader());
    }
}
