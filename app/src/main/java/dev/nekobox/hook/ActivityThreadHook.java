package dev.nekobox.hook;

import android.app.Activity;
import android.app.Application;
import android.app.Instrumentation;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageInfo;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Message;
import android.os.PersistableBundle;
import android.os.Process;
import android.util.Log;
import dev.nekobox.core.GuestApp;
import dev.nekobox.core.GuestInstaller;
import dev.nekobox.core.Reflect;
import dev.nekobox.proxy.ProxyActivity;
import dev.nekobox.xposed.XposedLoader;
import java.util.List;

/**
 * Intercepts ActivityThread.mH just before an activity is launched and swaps the stub's
 * ActivityInfo/Intent for the guest's. ActivityThread then builds a LoadedApk (and class
 * loader) for the guest APK itself, so the guest runs with its own code and resources.
 */
public final class ActivityThreadHook {
    private static final String TAG = "NEKO.ATHook";
    private static final int LAUNCH_ACTIVITY = 100;      // API <= 27
    private static final int EXECUTE_TRANSACTION = 159;  // API >= 28
    private ActivityThreadHook() {}

    public static void install(Context host, GuestApp app, XposedLoader xposed) throws Exception {
        Object at = Reflect.callStatic(Reflect.cls("android.app.ActivityThread"), "currentActivityThread", new Class<?>[0]);
        Handler h = (Handler) Reflect.get(at, "mH");
        Reflect.set(h, "mCallback", (Handler.Callback) msg -> { onMessage(host, app, msg); return false; });
        Reflect.set(at, "mInstrumentation", new BoxInstrumentation(app.pkg, host.getPackageName(), xposed));
    }

    private static void onMessage(Context host, GuestApp app, Message msg) {
        try {
            if (Build.VERSION.SDK_INT >= 28) {
                if (msg.what != EXECUTE_TRANSACTION) return;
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
            } else if (msg.what == LAUNCH_ACTIVITY) {
                Intent target = unwrap((Intent) Reflect.get(msg.obj, "intent"));
                if (target == null) return;
                Reflect.set(msg.obj, "intent", target);
                Reflect.set(msg.obj, "activityInfo", activityInfo(host, app, target));
            }
        } catch (Throwable t) {
            Log.e(TAG, "launch swap failed", t);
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
        if (Build.VERSION.SDK_INT >= 31) {
            try {
                Class<?> b = Class.forName("android.content.AttributionSource$Builder");
                Object builder = b.getConstructor(int.class).newInstance(Process.myUid());
                b.getMethod("setPackageName", String.class).invoke(builder, host);
                Reflect.set(c, "mAttributionSource", b.getMethod("build").invoke(builder));
            } catch (Throwable t) { Log.w(TAG, "attribution fix failed", t); }
        }
    }

    private static final class BoxInstrumentation extends Instrumentation {
        private final String guest, host;
        private final XposedLoader xp; // may be null

        BoxInstrumentation(String guest, String host, XposedLoader xp) { this.guest = guest; this.host = host; this.xp = xp; }

        @Override public void callApplicationOnCreate(Application app) {
            if (guest.equals(app.getPackageName())) {
                fixContext(app.getBaseContext(), host);
                if (xp != null) {
                    try { xp.onPackageLoad(app); } catch (Throwable t) { Log.e(TAG, "xposed load failed", t); }
                }
            }
            super.callApplicationOnCreate(app);
        }

        @Override public void callActivityOnCreate(Activity a, Bundle b) {
            if (guest.equals(a.getPackageName())) fixContext(a.getBaseContext(), host);
            super.callActivityOnCreate(a, b);
        }

        @Override public void callActivityOnCreate(Activity a, Bundle b, PersistableBundle p) {
            if (guest.equals(a.getPackageName())) fixContext(a.getBaseContext(), host);
            super.callActivityOnCreate(a, b, p);
        }
    }
}
