package nafa.nekolabs.nekocore.hook;

import android.app.ActivityManager;
import android.content.ComponentName;
import android.content.Context;
import nafa.nekolabs.nekocore.core.GuestApp;
import android.content.Intent;
import android.os.Build;
import nafa.nekolabs.nekocore.core.Reflect;
import nafa.nekolabs.nekocore.proxy.ProxyActivity;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;

/**
 * Wraps IActivityManager (and IActivityTaskManager on API 29+):
 *  - guest package name -> host package name in every String argument
 *  - startActivity* for a guest component -> routed through this slot's ProxyActivity
 */
public final class ActivityManagerHook {
    private ActivityManagerHook() {}

    public static void install(Context hostCtx, GuestApp app, int slot) throws Exception {
        final String guest = app.pkg, host = hostCtx.getPackageName();
        final GuestServices svc = new GuestServices(hostCtx, app);
        GuestBroadcasts.init(app, hostCtx);
        if (Build.VERSION.SDK_INT >= 26) {
            hookSingleton(hostCtx, ActivityManager.class, "IActivityManagerSingleton", "android.app.IActivityManager", guest, host, slot, svc);
        } else {
            hookSingleton(hostCtx, Reflect.cls("android.app.ActivityManagerNative"), "gDefault", "android.app.IActivityManager", guest, host, slot, svc);
        }
        if (Build.VERSION.SDK_INT >= 29) {
            hookSingleton(hostCtx, Reflect.cls("android.app.ActivityTaskManager"), "IActivityTaskManagerSingleton", "android.app.IActivityTaskManager", guest, host, slot, svc);
        }
    }

    private static void hookSingleton(Context hostCtx, Class<?> owner, String field, String iface, String guest, String host, int slot, GuestServices svc) throws Exception {
        Object singleton = Reflect.getStatic(owner, field);
        Object real = Reflect.call(singleton, "get", new Class<?>[0]); // forces creation
        Class<?> i = Reflect.cls(iface);
        Object proxy = Proxy.newProxyInstance(i.getClassLoader(), new Class<?>[]{i}, new H(real, guest, host, slot, svc, hostCtx));
        Reflect.set(singleton, "mInstance", proxy);
    }

    private static final class H extends Spoof.H {
        final String guest, host;
        final int slot;
        final GuestServices svc;
        final Context hostCtx;
        H(Object real, String guest, String host, int slot, GuestServices svc, Context hostCtx) { super(real); this.guest = guest; this.host = host; this.slot = slot; this.svc = svc; this.hostCtx = hostCtx; }

        @Override public Object invoke(Object proxy, Method m, Object[] args) throws Throwable {
            if (m.getName().equals("checkPermission") && args != null && args.length > 0 && args[0] instanceof String
                    && ((String) args[0]).endsWith(".DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION")) return 0; // PERMISSION_GRANTED
            Object handled = svc.handle(m.getName(), args);
            if (handled != GuestServices.NOT_HANDLED) return handled;
            Object bc = GuestBroadcasts.handle(m.getName(), args);
            if (bc != GuestServices.NOT_HANDLED) return bc;
            Object[] a = Spoof.pkgArgs(args, guest, host);
            if (a != null && m.getName().startsWith("startActivit")) {
                for (int i = 0; i < a.length; i++) {
                    if (a[i] instanceof Intent) {
                        Intent rw = IntentRewrites.rewrite((Intent) a[i], hostCtx);
                        if (rw != null) { a[i] = rw; continue; }
                        Intent alias = IntentRewrites.toGuest((Intent) a[i], hostCtx, GuestBroadcasts.app());
                        if (alias != null) a[i] = alias;
                        Intent it = (Intent) a[i];
                        ComponentName c = it.getComponent();
                        if (c != null && guest.equals(c.getPackageName())) a[i] = ProxyActivity.wrap(host, slot, guest, it);
                    }
                }
            }
            if (m.getName().equals("getContentProvider") && a != null && a.length > 2 && a[2] instanceof String) {
                Object local = ProviderHook.localHolder((String) a[2], GuestBroadcasts.app());
                if (local != null) { ProviderHook.wrapHolder(local, guest, host); return local; }
            }
            Object res = Spoof.invokeReal(real, m, a);
            GuestBroadcasts.after(m.getName(), a, res);
            if (res instanceof java.util.List && m.getName().equals("getRunningAppProcesses")) {
                for (Object o : (java.util.List<?>) res) {
                    if (o instanceof ActivityManager.RunningAppProcessInfo) {
                        ActivityManager.RunningAppProcessInfo pi = (ActivityManager.RunningAppProcessInfo) o;
                        if (pi.pid == android.os.Process.myPid()) { pi.processName = guest; pi.pkgList = new String[]{guest}; }
                    }
                }
            }
            if (res != null && m.getName().equals("getContentProvider")) ProviderHook.wrapHolder(res, guest, host);
            return res;
        }
    }
}
