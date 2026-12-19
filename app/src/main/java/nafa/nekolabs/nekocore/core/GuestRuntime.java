package nafa.nekolabs.nekocore.core;

import android.util.Log;
import nafa.nekolabs.nekocore.hook.ActivityManagerHook;
import nafa.nekolabs.nekocore.hook.ActivityThreadHook;
import nafa.nekolabs.nekocore.hook.LocationHook;
import nafa.nekolabs.nekocore.hook.PackageManagerHook;
import nafa.nekolabs.nekocore.nativebridge.NativeCore;
import nafa.nekolabs.nekocore.xposed.XposedLoader;
import java.io.File;
import org.json.JSONArray;

/** Runs once, very early, in each stub process (called from BoxApplication.attachBaseContext). */
public final class GuestRuntime {
    private static final String TAG = "NEKO.Runtime";
    private GuestRuntime() {}

    public static void bootstrap(int slot) {
        BoxCore core = BoxCore.get();
        core.setSlot(slot);
        String pkg = core.registry().slotOwner(slot);
        GuestApp app = pkg == null ? null : core.registry().get(pkg);
        if (app == null) { Diag.log(TAG, "slot " + slot + " has no owner; staying a plain process", null); return; }

        Reflect.exemptHiddenApis();
        Diag.i(TAG, "NekoCore build " + nafa.nekolabs.nekocore.BuildConfig.BUILD_ID + " (" + pkg + ")");

        File vroot = core.virtualRoot(pkg);
        new File(vroot, "data").mkdirs();
        new File(vroot, "data_de").mkdirs();
        new File(vroot, "sdcard").mkdirs();

        try {
            NativeCore.load();
            NativeCore.nativeInit(vroot.getPath(), pkg, core.hostPackage(), BoxCore.USER, app.sharedMode(), core.sharedStorage().getPath());
            JSONArray allow = app.passthrough();
            for (int i = 0; i < allow.length(); i++) NativeCore.nativeAddPassthrough(allow.optString(i));
            Diag.i(TAG, pkg + ": native hooks patched slots: " + NativeCore.nativeEnable());
            Diag.i(TAG, pkg + ": storage = " + core.sharedStorage());
        } catch (Throwable t) {
            Diag.e(TAG, "native layer failed; continuing with framework-level redirection only", t);
        }

        // Chromium locks WebView's data directory per process. All guests share NekoCore's data dir,
        // so a second process using WebView (e.g. microG's login page open in :p0) made every other
        // guest's WebView fail. Give each guest its own directory.
        try {
            android.webkit.WebView.setDataDirectorySuffix(pkg.replace('.', '_'));
        } catch (Throwable t) { Diag.log(TAG, "webview suffix: " + t, null); }

        try {
            ActivityManagerHook.install(core.context(), app, slot);
            PackageManagerHook.install(core.context(), app, core.hostPackage());
            LocationHook.install(pkg);
            nafa.nekolabs.nekocore.hook.ServiceHooks.install(pkg, core.hostPackage());
            nafa.nekolabs.nekocore.hook.ProviderHook.install(pkg, core.hostPackage());
            ActivityThreadHook.install(core.context(), app, XposedLoader.forApp(core, app));
        } catch (Throwable t) {
            Diag.e(TAG, "framework hooks failed", t);
        }
    }
}
