package dev.nekobox.hook;

import android.content.ComponentName;
import android.content.Context;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageInfo;
import dev.nekobox.core.GuestApp;
import dev.nekobox.core.GuestInstaller;
import dev.nekobox.core.Reflect;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;

/** Makes the guest's own package visible to itself; everything else is forwarded with host name. */
public final class PackageManagerHook {
    private PackageManagerHook() {}

    public static void install(Context host, GuestApp app, String hostPkg) throws Exception {
        Class<?> at = Reflect.cls("android.app.ActivityThread");
        Object real = Reflect.callStatic(at, "getPackageManager", new Class<?>[0]);
        Class<?> ipm = Reflect.cls("android.content.pm.IPackageManager");
        Object proxy = Proxy.newProxyInstance(ipm.getClassLoader(), new Class<?>[]{ipm}, new H(real, host, app, hostPkg));
        Reflect.setStatic(at, "sPackageManager", proxy);
    }

    private static final class H extends Spoof.H {
        final Context host; final GuestApp app; final String hostPkg;
        H(Object real, Context host, GuestApp app, String hostPkg) { super(real); this.host = host; this.app = app; this.hostPkg = hostPkg; }

        @Override public Object invoke(Object proxy, Method m, Object[] args) throws Throwable {
            String n = m.getName();
            if (args != null && args.length > 0) {
                if ((n.equals("getPackageInfo") || n.equals("getApplicationInfo")) && app.pkg.equals(args[0])) {
                    PackageInfo pi = GuestInstaller.packageInfo(host, app, 0);
                    if (pi != null) return n.equals("getPackageInfo") ? pi : pi.applicationInfo;
                }
                if (n.equals("getActivityInfo") && args[0] instanceof ComponentName
                        && app.pkg.equals(((ComponentName) args[0]).getPackageName())) {
                    PackageInfo pi = GuestInstaller.packageInfo(host, app, 0);
                    if (pi != null && pi.activities != null) {
                        for (ActivityInfo ai : pi.activities) if (ai.name.equals(((ComponentName) args[0]).getClassName())) return ai;
                    }
                }
            }
            return Spoof.invokeReal(real, m, Spoof.pkgArgs(args, app.pkg, hostPkg));
        }
    }
}
