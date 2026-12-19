package nafa.nekolabs.nekocore.hook;

import nafa.nekolabs.nekocore.core.Diag;
import nafa.nekolabs.nekocore.core.Reflect;
import java.lang.reflect.Proxy;
import android.app.Application;
import android.content.Context;
import android.content.pm.PackageInfo;
import android.content.pm.ProviderInfo;
import nafa.nekolabs.nekocore.core.GuestApp;
import nafa.nekolabs.nekocore.core.GuestInstaller;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

/** ContentProvider calls (Settings, MediaStore, contacts...) carry the caller's package: spoof it. */
public final class ProviderHook {
    private static final String TAG = "NEKO.Providers";
    private ProviderHook() {}

    private static volatile List<ProviderInfo> guestProviders;

    /**
     * A guest provider that is not registered in this process yet (not installed at start, or it failed then) must
     * never go to the system: the phone's real copy of the same app would answer with a permission error.
     * Install it now and hand back a holder for the local instance. Returns null when it is not a guest provider.
     */
    static Object localHolder(String authority, GuestApp app) {
        if (authority == null || app == null) return null;
        try {
            Object at = Reflect.callStatic(Reflect.cls("android.app.ActivityThread"), "currentActivityThread", new Class<?>[0]);
            Application ap = (Application) Reflect.call(at, "getApplication", new Class<?>[0]);
            if (ap == null) { Diag.e(TAG, "no application yet for " + authority, null); return null; }
            List<ProviderInfo> all = guestProviders;
            if (all == null) {
                PackageInfo pi = GuestInstaller.packageInfo(ap, app, 0);
                all = pi == null || pi.providers == null ? new ArrayList<>() : Arrays.asList(pi.providers);
                guestProviders = all;
            }
            ProviderInfo hit = null;
            for (ProviderInfo p : all) {
                if (p.authority == null) continue;
                for (String a : p.authority.split(";")) if (a.equals(authority)) hit = p;
            }
            if (hit == null) { Diag.e(TAG, "authority not a guest provider: " + authority + " (guest has " + all.size() + ")", null); return null; }
            Class<?>[] sig = {Context.class, String.class, int.class, boolean.class};
            Object local = Reflect.call(at, "acquireExistingProvider", sig, ap, authority, 0, true);
            if (local == null) {
                List<ProviderInfo> one = new ArrayList<>();
                one.add(hit);
                Reflect.call(at, "installContentProviders", new Class<?>[]{Context.class, List.class}, ap, one);
                local = Reflect.call(at, "acquireExistingProvider", sig, ap, authority, 0, true);
            }
            if (local == null) { Diag.log(TAG, "could not install guest provider " + authority, null); return null; }
            Object holder = Reflect.cls("android.app.ContentProviderHolder").getConstructor(ProviderInfo.class).newInstance(hit);
            Reflect.set(holder, "provider", local);
            Reflect.set(holder, "noReleaseNeeded", true);
            Diag.e(TAG, "serving guest provider locally: " + authority, null);
            return holder;
        } catch (Throwable t) { Diag.log(TAG, "localHolder " + authority + ": " + t, null); return null; }
    }

    /** Called on the result of IActivityManager.getContentProvider. */
    static void wrapHolder(Object holder, String guest, String host) {
        try {
            Object p = Reflect.get(holder, "provider");
            Class<?> ic = Reflect.cls("android.content.IContentProvider");
            if (p == null || Proxy.isProxyClass(p.getClass()) || !ic.isInstance(p)) return;
            Reflect.set(holder, "provider", ServiceHooks.proxyFor(ic, p, guest, host));
        } catch (Throwable t) { Diag.log(TAG, "wrapHolder: " + t, null); }
    }

    /** Providers acquired before our hooks were installed, and Settings' cached holders. */
    public static void install(String guest, String host) {
        try {
            Object at = Reflect.callStatic(Reflect.cls("android.app.ActivityThread"), "currentActivityThread", new Class<?>[0]);
            Map<?, ?> map = (Map<?, ?>) Reflect.get(at, "mProviderMap");
            Class<?> ic = Reflect.cls("android.content.IContentProvider");
            for (Object rec : new ArrayList<>(map.values())) {
                try {
                    Object p = Reflect.get(rec, "mProvider");
                    if (p == null || Proxy.isProxyClass(p.getClass()) || p.getClass().getName().contains("ContentProvider$Transport")) continue;
                    Object w = ServiceHooks.proxyFor(ic, p, guest, host);
                    Reflect.set(rec, "mProvider", w);
                    Object h = Reflect.get(rec, "mHolder");
                    if (h != null) Reflect.set(h, "provider", w);
                } catch (Throwable ignored) {}
            }
        } catch (Throwable t) { Diag.log(TAG, "existing providers: " + t, null); }
        for (String c : new String[]{"android.provider.Settings$Global", "android.provider.Settings$Secure", "android.provider.Settings$System"}) {
            try {
                Object holder = Reflect.getStatic(Reflect.cls(c), "sProviderHolder");
                Reflect.set(holder, "mContentProvider", null); // forces a fresh (wrapped) acquire
            } catch (Throwable ignored) {}
        }
    }
}
