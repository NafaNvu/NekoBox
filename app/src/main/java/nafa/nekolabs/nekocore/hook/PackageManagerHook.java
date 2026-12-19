package nafa.nekolabs.nekocore.hook;

import android.content.ComponentName;
import android.content.Context;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageInfo;
import android.content.pm.Signature;
import nafa.nekolabs.nekocore.core.BoxCore;
import nafa.nekolabs.nekocore.core.GoogleSigs;
import nafa.nekolabs.nekocore.core.GuestApp;
import nafa.nekolabs.nekocore.core.GuestInstaller;
import nafa.nekolabs.nekocore.core.Reflect;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Makes the guest's own package visible to itself, shows microG (if installed in the sandbox)
 * as "com.google.android.gms" with Google's signature, and forwards the rest with the host name.
 */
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
        /** Enabled/disabled state of the guest's own components and package: the real PMS does not know them. */
        final ConcurrentHashMap<String, Integer> enabled = new ConcurrentHashMap<>();
        H(Object real, Context host, GuestApp app, String hostPkg) { super(real); this.host = host; this.app = app; this.hostPkg = hostPkg; }

        @Override public Object invoke(Object proxy, Method m, Object[] args) throws Throwable {
            String n = m.getName();
            // Guest and host share one uid: apps (microG's service broker, for one) verify that a calling package
            // name belongs to the caller's uid via getPackagesForUid, so the guest's name must be in that list.
            if (n.equals("getPackagesForUid") && args != null && args.length > 0 && args[0] instanceof Integer
                    && (Integer) args[0] == android.os.Process.myUid()) {
                String[] r = (String[]) Spoof.invokeReal(real, m, args);
                if (r == null) return new String[]{app.pkg};
                // Callers that take "the" package of a uid take the first one: that must be the guest.
                java.util.List<String> l = new java.util.ArrayList<>();
                l.add(app.pkg);
                for (String x : r) if (!app.pkg.equals(x)) l.add(x);
                return l.toArray(new String[0]);
            }
            if (args != null && args.length > 0) {
                if (args[0] instanceof ComponentName && app.pkg.equals(((ComponentName) args[0]).getPackageName())) {
                    ComponentName cn = (ComponentName) args[0];
                    if (n.equals("setComponentEnabledSetting") && args.length > 1 && args[1] instanceof Integer) {
                        enabled.put(cn.flattenToString(), (Integer) args[1]);
                        return null;
                    }
                    if (n.equals("getComponentEnabledSetting")) {
                        Integer v = enabled.get(cn.flattenToString());
                        return v == null ? 0 : v;
                    }
                    if (n.equals("getReceiverInfo") || n.equals("getServiceInfo") || n.equals("getProviderInfo")) {
                        PackageInfo pi = GuestInstaller.packageInfo(host, app, flagsOf(args));
                        android.content.pm.ComponentInfo[] list = pi == null ? null
                                : n.equals("getReceiverInfo") ? pi.receivers : n.equals("getServiceInfo") ? pi.services : pi.providers;
                        if (list != null) for (android.content.pm.ComponentInfo ci : list) if (ci.name.equals(cn.getClassName())) return ci;
                    }
                }
                if (args[0] instanceof String && app.pkg.equals(args[0])) {
                    if (n.equals("setApplicationEnabledSetting") && args.length > 1 && args[1] instanceof Integer) {
                        enabled.put(app.pkg, (Integer) args[1]);
                        return null;
                    }
                    if (n.equals("getApplicationEnabledSetting")) {
                        Integer v = enabled.get(app.pkg);
                        return v == null ? 0 : v;
                    }
                }
                if ((n.equals("getPackageInfo") || n.equals("getApplicationInfo")) && app.pkg.equals(args[0])) {
                    PackageInfo pi = GuestInstaller.packageInfo(host, app, flagsOf(args));
                    if (pi != null) return n.equals("getPackageInfo") ? pi : pi.applicationInfo;
                }
                if ((n.equals("getPackageInfo") || n.equals("getApplicationInfo")) && args[0] instanceof String
                        && GoogleSigs.isGoogle((String) args[0])) {
                    PackageInfo pi = microG((String) args[0]);
                    if (pi != null) return n.equals("getPackageInfo") ? pi : pi.applicationInfo;
                }
                if (n.equals("getActivityInfo") && args[0] instanceof ComponentName
                        && app.pkg.equals(((ComponentName) args[0]).getPackageName())) {
                    PackageInfo pi = GuestInstaller.packageInfo(host, app, flagsOf(args));
                    if (pi != null && pi.activities != null) {
                        for (ActivityInfo ai : pi.activities) if (ai.name.equals(((ComponentName) args[0]).getClassName())) return ai;
                    }
                }
            }
            Object res = Spoof.invokeReal(real, m, Spoof.pkgArgs(args, app.pkg, hostPkg));
            // IPackageInstaller also checks the caller's package name: give it the same spoofing.
            if (res != null && n.equals("getPackageInstaller") && m.getReturnType().isInterface() && !Proxy.isProxyClass(res.getClass()))
                return GuestInstallerHook.wrap(m.getReturnType(), res, host, app, hostPkg);
            return res;
        }

        /** The caller's PackageManager flags (GET_META_DATA, GET_SIGNATURES, ...): args[1] is an int, or a long on Android 13+. */
        private static int flagsOf(Object[] args) {
            return args != null && args.length > 1 && args[1] instanceof Number ? (int) ((Number) args[1]).longValue() : 0;
        }

        private PackageInfo microG(String pkg) {
            GuestApp g = BoxCore.get().registry().get(pkg);
            if (g == null) return null; // not installed in the sandbox -> fall through to the real system
            PackageInfo pi = GuestInstaller.packageInfo(host, g, 0);
            if (pi == null) return null;
            Signature[] s = GoogleSigs.load(host, pkg);
            if (s != null) pi.signatures = s;
            return pi;
        }
    }
}
