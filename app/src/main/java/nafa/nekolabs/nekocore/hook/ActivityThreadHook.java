package nafa.nekolabs.nekocore.hook;

import android.app.Activity;
import android.app.Application;
import android.app.Instrumentation;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageInfo;
import android.content.pm.ProviderInfo;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Message;
import android.os.PersistableBundle;
import android.os.Process;
import nafa.nekolabs.nekocore.core.Diag;
import nafa.nekolabs.nekocore.core.GuestApp;
import nafa.nekolabs.nekocore.core.GuestInstaller;
import nafa.nekolabs.nekocore.core.Reflect;
import nafa.nekolabs.nekocore.nativebridge.NativeCore;
import nafa.nekolabs.nekocore.proxy.ProxyActivity;
import nafa.nekolabs.nekocore.xposed.XposedLoader;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Intercepts ActivityThread.mH just before an activity is launched and swaps the stub's
 * ActivityInfo/Intent for the guest's. ActivityThread then builds a LoadedApk (and class
 * loader) for the guest APK itself, so the guest runs with its own code and resources.
 */
public final class ActivityThreadHook {
    private static final String TAG = "NEKO.ATHook";
    private static int launchActivity = 100;      // API <= 27
    private static int executeTransaction = 159;  // API >= 28
    private ActivityThreadHook() {}

    private static int constant(String name, int fallback) {
        try { return (Integer) Reflect.getStatic(Class.forName("android.app.ActivityThread$H"), name); }
        catch (Throwable t) { return fallback; }
    }

    public static void install(Context host, GuestApp app, XposedLoader xposed) throws Exception {
        launchActivity = constant("LAUNCH_ACTIVITY", 100);
        executeTransaction = constant("EXECUTE_TRANSACTION", 159);

        Object at = Reflect.callStatic(Reflect.cls("android.app.ActivityThread"), "currentActivityThread", new Class<?>[0]);
        Handler h = (Handler) Reflect.get(at, "mH");
        Reflect.set(h, "mCallback", (Handler.Callback) msg -> { onMessage(host, app, msg); return false; });

        // Replace Instrumentation with a subclass that carries over the original's state.
        Instrumentation base = (Instrumentation) Reflect.get(at, "mInstrumentation");
        BoxInstrumentation bi = new BoxInstrumentation(app, host.getPackageName(), xposed);
        for (Field f : Instrumentation.class.getDeclaredFields()) {
            if (Modifier.isStatic(f.getModifiers())) continue;
            try { f.setAccessible(true); f.set(bi, f.get(base)); } catch (Throwable ignored) {}
        }
        Reflect.set(at, "mInstrumentation", bi);
    }

    private static void onMessage(Context host, GuestApp app, Message msg) {
        try {
            if (Build.VERSION.SDK_INT >= 28) {
                if (msg.what != executeTransaction) return;
                List<?> items = (List<?>) Reflect.get(msg.obj, "mActivityCallbacks");
                if (items == null) return;
                for (Object it : items) {
                    if (it.getClass().getName().endsWith("LaunchActivityItem")) {
                        Intent stub = (Intent) Reflect.get(it, "mIntent");
                        Intent target = unwrap(stub);
                        if (target == null) continue;
                        Reflect.set(it, "mIntent", target);
                        Reflect.set(it, "mInfo", activityInfo(host, app, target));
                    }
                }
            } else if (msg.what == launchActivity) {
                Intent target = unwrap((Intent) Reflect.get(msg.obj, "intent"));
                if (target == null) return;
                Reflect.set(msg.obj, "intent", target);
                Reflect.set(msg.obj, "activityInfo", activityInfo(host, app, target));
            }
        } catch (Throwable t) {
            Diag.e(TAG, "launch swap failed", t);
        }
    }

    private static Intent unwrap(Intent stub) {
        if (stub == null) return null;
        stub.setExtrasClassLoader(Intent.class.getClassLoader());
        return stub.getParcelableExtra(ProxyActivity.EXTRA_TARGET);
    }

    private static ActivityInfo activityInfo(Context host, GuestApp app, Intent target) {
        ComponentName c = target.getComponent();
        PackageInfo pi = GuestInstaller.packageInfo(host, app, 0);
        if (pi == null) throw new IllegalStateException("cannot read " + app.apk());
        if (pi.activities != null) {
            for (ActivityInfo ai : pi.activities) if (ai.name.equals(c.getClassName())) return ai;
        }
        ActivityInfo ai = new ActivityInfo(); // e.g. activity-alias: fall back to a bare record
        ai.name = c.getClassName();
        ai.packageName = app.pkg;
        ai.applicationInfo = pi.applicationInfo;
        ai.processName = pi.applicationInfo.processName;
        return ai;
    }

    /**
     * Contexts of the guest carry the guest package name as "op package"/attribution source, and
     * system services reject a package that does not belong to our uid. Present the host name
     * to the system instead (getPackageName() for the guest is unchanged).
     */
    static void fixContext(Context c, String host) {
        if (c == null) return;
        try { Reflect.set(c, "mOpPackageName", host); } catch (Throwable ignored) {}
        try { Reflect.set(c.getContentResolver(), "mPackageName", host); } catch (Throwable ignored) {}
        if (Build.VERSION.SDK_INT >= 31) {
            try {
                Class<?> b = Class.forName("android.content.AttributionSource$Builder");
                Object builder = b.getConstructor(int.class).newInstance(Process.myUid());
                b.getMethod("setPackageName", String.class).invoke(builder, host);
                Reflect.set(c, "mAttributionSource", b.getMethod("build").invoke(builder));
            } catch (Throwable t) { Diag.log(TAG, "attribution fix failed", t); }
        }
    }

    /**
     * Our stand-in process is named "nafa.nekolabs.nekocore:pN". Guests expect to run in a process named after their package
     * (Application.getProcessName(), "main process" checks in many SDKs).
     */
    private static void presentAsMainProcess(String pkg) {
        try {
            Object at = Reflect.callStatic(Reflect.cls("android.app.ActivityThread"), "currentActivityThread", new Class<?>[0]);
            Object bound = Reflect.get(at, "mBoundApplication");
            if (bound != null) Reflect.set(bound, "processName", pkg);
        } catch (Throwable t) { Diag.log(TAG, "processName: " + t, null); }
    }

    /** Guest native libs may be loaded at any time; re-scan so their file IO is redirected too. */
    private static void rescanNative() {
        try { NativeCore.nativeEnable(); } catch (Throwable ignored) {}
        startRescanLoop();
    }

    private static volatile boolean rescanLoop;
    /** WebView/Chromium and other engines dlopen their libraries lazily; keep patching new ones. */
    private static synchronized void startRescanLoop() {
        if (rescanLoop) return;
        rescanLoop = true;
        Thread t = new Thread(() -> {
            while (true) {
                try { Thread.sleep(1500); NativeCore.nativeEnable(); } catch (InterruptedException e) { return; } catch (Throwable ignored) {}
            }
        }, "neko-rescan");
        t.setDaemon(true);
        t.start();
    }

    private static final class BoxInstrumentation extends Instrumentation {
        private final GuestApp app;
        private final String host;
        private final XposedLoader xp; // may be null

        BoxInstrumentation(GuestApp app, String host, XposedLoader xp) { this.app = app; this.host = host; this.xp = xp; }

        /** The framework installs a process' ContentProviders before Application.onCreate; guests skipped that. */
        private void installProviders(Application a) {
            try {
                PackageInfo pi = GuestInstaller.packageInfo(a, app, android.content.pm.PackageManager.MATCH_DISABLED_COMPONENTS);
                Diag.e(TAG, app.pkg + ": guest providers to install = " + (pi == null || pi.providers == null ? -1 : pi.providers.length), null);
                if (pi == null || pi.providers == null || pi.providers.length == 0) return;
                Object at = Reflect.callStatic(Reflect.cls("android.app.ActivityThread"), "currentActivityThread", new Class<?>[0]);
                // One at a time: ActivityThread throws on the first provider it cannot instantiate (for example a class
                // in a dex file the app loads later) and would skip every provider after it. Failed ones are retried
                // on demand by ProviderHook.localHolder.
                for (ProviderInfo p : pi.providers) {
                    try {
                        List<ProviderInfo> one = new ArrayList<>();
                        one.add(p);
                        Reflect.call(at, "installContentProviders", new Class<?>[]{Context.class, List.class}, a, one);
                    } catch (Throwable t) { Diag.e(TAG, "provider " + p.name + " not installed yet: " + t, null); }
                }
            } catch (Throwable t) { Diag.e(TAG, "installing guest providers failed", t); }
        }

        /** Runs before Application.attachBaseContext: the earliest point where the guest's context is reachable. */
        @Override public Application newApplication(ClassLoader cl, String className, Context context)
                throws InstantiationException, IllegalAccessException, ClassNotFoundException {
            if (context != null && app.pkg.equals(context.getPackageName())) { fixContext(context, host); presentAsMainProcess(app.pkg); }
            return super.newApplication(cl, className, context);
        }

        @Override public void callApplicationOnCreate(Application a) {
            if (app.pkg.equals(a.getPackageName())) {
                fixContext(a.getBaseContext(), host);
                rescanNative();
                installProviders(a);
                if (xp != null) {
                    try { xp.onPackageLoad(a); } catch (Throwable t) { Diag.e(TAG, "xposed load failed", t); }
                }
            }
            try {
                super.callApplicationOnCreate(a);
            } catch (RuntimeException e) {
                if (app.pkg.equals(a.getPackageName())) Diag.e(TAG, app.pkg + " Application.onCreate crashed", e);
                throw e;
            }
            if (app.pkg.equals(a.getPackageName())) { rescanNative(); GuestControl.install(); }
        }

        @Override public void callActivityOnResume(Activity a) {
            super.callActivityOnResume(a);
            if (app.pkg.equals(a.getPackageName())) GuestControl.onResume(a);
        }

        /**
         * On a real launch the Application exists before the first Activity is instantiated. ActivityThread only
         * makes it afterwards for our guests, which breaks apps that install extra dex files in Application
         * (Facebook Lite's "splitdex"). Create it first.
         */
        @Override public Activity newActivity(ClassLoader cl, String className, Intent intent)
                throws InstantiationException, IllegalAccessException, ClassNotFoundException {
            try {
                ComponentName c = intent == null ? null : intent.getComponent();
                if (c != null && app.pkg.equals(c.getPackageName())) ensureApplication(cl);
            } catch (Throwable t) { Diag.log(TAG, "early application failed: " + t, null); }
            return super.newActivity(cl, className, intent);
        }

        private void ensureApplication(ClassLoader cl) throws Exception {
            Object at = Reflect.callStatic(Reflect.cls("android.app.ActivityThread"), "currentActivityThread", new Class<?>[0]);
            Object pkgs = Reflect.get(at, "mPackages");
            if (!(pkgs instanceof java.util.Map)) return;
            for (Object ref : new ArrayList<>(((java.util.Map<?, ?>) pkgs).values())) {
                Object lo = ref instanceof java.lang.ref.WeakReference ? ((java.lang.ref.WeakReference<?>) ref).get() : ref;
                if (lo == null) continue;
                String pn = (String) Reflect.call(lo, "getPackageName", new Class<?>[0]);
                if (!app.pkg.equals(pn)) continue;
                Reflect.call(lo, "makeApplication", new Class<?>[]{boolean.class, Instrumentation.class}, false, this);
                return;
            }
        }

        @Override public void callActivityOnCreate(Activity a, Bundle b) {
            if (app.pkg.equals(a.getPackageName())) { fixContext(a.getBaseContext(), host); rescanNative(); }
            guardedCreate(a, () -> super.callActivityOnCreate(a, b));
        }

        @Override public void callActivityOnCreate(Activity a, Bundle b, PersistableBundle p) {
            if (app.pkg.equals(a.getPackageName())) { fixContext(a.getBaseContext(), host); rescanNative(); }
            guardedCreate(a, () -> super.callActivityOnCreate(a, b, p));
        }

        private void guardedCreate(Activity a, Runnable r) {
            try { r.run(); }
            catch (RuntimeException e) {
                Diag.e(TAG, a.getClass().getName() + " onCreate crashed", e);
                throw e;
            }
        }
    }
}
