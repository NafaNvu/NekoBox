package dev.nekobox.hook;

import android.os.IBinder;
import dev.nekobox.core.Diag;
import dev.nekobox.core.Reflect;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.Map;

/**
 * Generic wrapper: every listed system service is replaced (in ServiceManager's cache) by a proxy
 * that rewrites the guest package name to the host's before the call reaches system_server.
 */
public final class ServiceHooks {
    private static final String TAG = "NEKO.Services";
    // "activity", "package" and "location" have dedicated hooks.
    private static final String[] SERVICES = {
            "appops", "notification", "alarm", "clipboard", "connectivity", "wifi", "phone", "telephony.registry",
            "isub", "audio", "media_session", "vibrator", "power", "jobscheduler", "content", "account", "user",
            "usagestats", "input_method", "statusbar", "device_policy", "batterystats", "network_management",
            "netstats", "uimode", "accessibility", "display", "bluetooth_manager", "shortcut", "launcherapps",
            "wallpaper", "window", "permissionmgr", "role", "mount", "storagestats", "sensor_privacy",
            "media_projection", "companiondevice", "restrictions", "appwidget", "clipboard",
    };
    private ServiceHooks() {}

    static Object proxyFor(Class<?> iface, Object real, String guest, String host) {
        return Proxy.newProxyInstance(iface.getClassLoader(), new Class<?>[]{iface}, new Handler(real, guest, host));
    }

    public static void install(String guest, String host) {
        for (String n : SERVICES) {
            try { wrap(n, guest, host); } catch (Throwable t) { Diag.log(TAG, "skip service " + n + ": " + t, null); }
        }
        try { hookUriGrants(guest, host); } catch (Throwable t) { Diag.log(TAG, "uri grants: " + t, null); }
        try { fixStaticService("android.app.NotificationManager", "sService", "android.app.INotificationManager", guest, host); }
        catch (Throwable t) { Diag.log(TAG, "notification static: " + t, null); }
        try { fixWindowStatics(guest, host); } catch (Throwable t) { Diag.log(TAG, "window statics: " + t, null); }
    }

    @SuppressWarnings("unchecked")
    private static void wrap(String name, String guest, String host) throws Exception {
        Class<?> sm = Reflect.cls("android.os.ServiceManager");
        Map<String, IBinder> cache = (Map<String, IBinder>) Reflect.getStatic(sm, "sCache");
        IBinder cached = cache.get(name);
        if (cached != null && Proxy.isProxyClass(cached.getClass())) return; // already wrapped
        IBinder real = (IBinder) Reflect.callStatic(sm, "getService", new Class<?>[]{String.class}, name);
        if (real == null) return;
        final String desc = real.getInterfaceDescriptor();
        Class<?> iface = Class.forName(desc);
        Class<?> stub = Class.forName(desc + "$Stub");
        Object realIface = stub.getMethod("asInterface", IBinder.class).invoke(null, real);
        final Object proxy = proxyFor(iface, realIface, guest, host);
        IBinder fake = (IBinder) Proxy.newProxyInstance(IBinder.class.getClassLoader(), new Class<?>[]{IBinder.class},
                (p, m, a) -> {
                    if ("queryLocalInterface".equals(m.getName()) && a != null && desc.equals(a[0])) return proxy;
                    try { return m.invoke(real, a); } catch (InvocationTargetException e) { throw e.getCause(); }
                });
        cache.put(name, fake);
    }

    /** ContentResolver.getPersistedUriPermissions etc. go through UriGrantsManager's singleton (API 29+). */
    private static void hookUriGrants(String guest, String host) throws Exception {
        if (android.os.Build.VERSION.SDK_INT < 29) return;
        Object singleton = Reflect.getStatic(Reflect.cls("android.app.UriGrantsManager"), "IUriGrantsManagerSingleton");
        Object real = Reflect.call(singleton, "get", new Class<?>[0]);
        if (real == null || Proxy.isProxyClass(real.getClass())) return;
        Reflect.set(singleton, "mInstance", proxyFor(Reflect.cls("android.app.IUriGrantsManager"), real, guest, host));
    }

    /** A static service field that may already hold the real binder from before our hooks ran. */
    private static void fixStaticService(String owner, String field, String iface, String guest, String host) throws Exception {
        Class<?> c = Reflect.cls(owner);
        Object v = Reflect.getStatic(c, field);
        if (v != null && !Proxy.isProxyClass(v.getClass())) Reflect.setStatic(c, field, proxyFor(Reflect.cls(iface), v, guest, host));
    }

    /** WindowManagerGlobal may already hold real binders from before our hooks ran. */
    private static void fixWindowStatics(String guest, String host) throws Exception {
        Class<?> wmg = Reflect.cls("android.view.WindowManagerGlobal");
        Object ws = Reflect.getStatic(wmg, "sWindowSession");
        if (ws != null && !Proxy.isProxyClass(ws.getClass()))
            Reflect.setStatic(wmg, "sWindowSession", proxyFor(Reflect.cls("android.view.IWindowSession"), ws, guest, host));
        Object wm = Reflect.getStatic(wmg, "sWindowManagerService");
        if (wm != null && !Proxy.isProxyClass(wm.getClass()))
            Reflect.setStatic(wmg, "sWindowManagerService", proxyFor(Reflect.cls("android.view.IWindowManager"), wm, guest, host));
    }

    private static final class Handler extends Spoof.H {
        final String guest, host;
        Handler(Object real, String guest, String host) { super(real); this.guest = guest; this.host = host; }

        @Override public Object invoke(Object proxy, Method m, Object[] args) throws Throwable {
            Object res = Spoof.invokeReal(real, m, Spoof.pkgArgs(args, guest, host));
            // IWindowManager.openSession returns the per-process IWindowSession: wrap it too.
            if (res != null && m.getName().equals("openSession") && m.getReturnType().isInterface())
                return proxyFor(m.getReturnType(), res, guest, host);
            return res;
        }
    }
}
