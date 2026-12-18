package nafa.nekolabs.nekocore.hook;

import android.os.Build;
import android.view.WindowManager;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;

/** Shared bits for dynamic-proxy hooks. */
final class Spoof {
    private Spoof() {}

    /** The system only knows the host package for our uid, so guest -> host in every package-bearing argument. */
    static Object[] pkgArgs(Object[] args, String guest, String host) {
        if (args == null) return null;
        Object[] a = args.clone();
        for (int i = 0; i < a.length; i++) a[i] = one(a[i], guest, host);
        return a;
    }

    private static Object one(Object v, String guest, String host) {
        if (v == null) return null;
        if (v instanceof String) return guest.equals(v) ? host : v;
        if (v instanceof WindowManager.LayoutParams) {
            WindowManager.LayoutParams lp = (WindowManager.LayoutParams) v;
            if (guest.equals(lp.packageName)) lp.packageName = host;
            return v;
        }
        if (Build.VERSION.SDK_INT >= 31 && v.getClass().getName().equals("android.content.AttributionSource")) {
            try {
                String pkg = (String) v.getClass().getMethod("getPackageName").invoke(v);
                if (!guest.equals(pkg)) return v;
                int uid = (Integer) v.getClass().getMethod("getUid").invoke(v);
                String tag = (String) v.getClass().getMethod("getAttributionTag").invoke(v);
                Class<?> b = Class.forName("android.content.AttributionSource$Builder");
                Object builder = b.getConstructor(int.class).newInstance(uid);
                b.getMethod("setPackageName", String.class).invoke(builder, host);
                b.getMethod("setAttributionTag", String.class).invoke(builder, tag);
                return b.getMethod("build").invoke(builder);
            } catch (Throwable ignored) {}
        }
        return v;
    }

    static Object invokeReal(Object real, Method m, Object[] args) throws Throwable {
        try { return m.invoke(real, args); }
        catch (InvocationTargetException e) { throw e.getCause(); }
    }

    abstract static class H implements InvocationHandler {
        final Object real;
        H(Object real) { this.real = real; }
    }
}
