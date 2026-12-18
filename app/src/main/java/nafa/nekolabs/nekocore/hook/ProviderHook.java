package nafa.nekolabs.nekocore.hook;

import nafa.nekolabs.nekocore.core.Diag;
import nafa.nekolabs.nekocore.core.Reflect;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Map;

/** ContentProvider calls (Settings, MediaStore, contacts...) carry the caller's package: spoof it. */
public final class ProviderHook {
    private static final String TAG = "NEKO.Providers";
    private ProviderHook() {}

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
