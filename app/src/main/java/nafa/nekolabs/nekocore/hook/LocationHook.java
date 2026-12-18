package nafa.nekolabs.nekocore.hook;

import android.location.Location;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.IBinder;
import android.os.SystemClock;
import nafa.nekolabs.nekocore.core.BoxCore;
import nafa.nekolabs.nekocore.core.GuestApp;
import nafa.nekolabs.nekocore.core.Reflect;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Map;

/**
 * Per-app mock location. Replaces the "location" binder in ServiceManager's cache so the
 * guest's LocationManager talks to us. When the user's fake location is ON for this app,
 * last-location calls return it and listener registrations are fed by a 1 Hz ticker instead
 * of the real provider. When OFF everything is forwarded untouched.
 */
public final class LocationHook {
    private LocationHook() {}

    @SuppressWarnings("unchecked")
    public static void install(String guestPkg) throws Exception {
        Class<?> sm = Reflect.cls("android.os.ServiceManager");
        IBinder realBinder = (IBinder) Reflect.callStatic(sm, "getService", new Class<?>[]{String.class}, "location");
        if (realBinder == null) return;
        Class<?> stub = Reflect.cls("android.location.ILocationManager$Stub");
        Object realIface = Reflect.callStatic(stub, "asInterface", new Class<?>[]{IBinder.class}, realBinder);
        Class<?> iface = Reflect.cls("android.location.ILocationManager");
        Object proxy = Proxy.newProxyInstance(iface.getClassLoader(), new Class<?>[]{iface}, new H(realIface, guestPkg));
        IBinder fakeBinder = (IBinder) Proxy.newProxyInstance(IBinder.class.getClassLoader(), new Class<?>[]{IBinder.class},
                (p, m, a) -> {
                    if ("queryLocalInterface".equals(m.getName())) return proxy;
                    try { return m.invoke(realBinder, a); } catch (InvocationTargetException e) { throw e.getCause(); }
                });
        ((Map<String, IBinder>) Reflect.getStatic(sm, "sCache")).put("location", fakeBinder);
    }

    private static final class H extends Spoof.H {
        private final String guest;
        private final Map<Object, Runnable> tickers = new IdentityHashMap<>();
        private final Handler handler;

        H(Object real, String guest) {
            super(real);
            this.guest = guest;
            HandlerThread t = new HandlerThread("bbrs-fakeloc");
            t.start();
            handler = new Handler(t.getLooper());
        }

        private GuestApp.FakeLocation cfg() {
            GuestApp a = BoxCore.get().registry().get(guest);
            return a == null ? new GuestApp.FakeLocation() : a.fake();
        }

        private static Location build(GuestApp.FakeLocation f) {
            Location l = new Location("gps");
            l.setLatitude(f.lat);
            l.setLongitude(f.lng);
            l.setAltitude(f.alt);
            l.setAccuracy((float) f.accuracy);
            l.setTime(System.currentTimeMillis());
            l.setElapsedRealtimeNanos(SystemClock.elapsedRealtimeNanos());
            return l;
        }

        @Override public Object invoke(Object proxy, Method m, Object[] args) throws Throwable {
            String n = m.getName();
            GuestApp.FakeLocation f = cfg();
            if (f.on && args != null) {
                if (n.equals("getLastLocation") && Location.class.isAssignableFrom(m.getReturnType())) return build(f);
                if (n.equals("getCurrentLocation")) { // API 30+: ILocationCallback.onLocation(Location)
                    for (Object a : args) if (a != null && hasMethod(a, "onLocation")) { call(a, "onLocation", build(f)); return null; }
                }
                if (n.equals("requestLocationUpdates") || n.equals("registerLocationListener")) {
                    for (Object a : args) if (a != null && hasMethod(a, "onLocationChanged")) { startTicker(a); return null; }
                }
                if (n.equals("removeUpdates") || n.equals("unregisterLocationListener")) {
                    for (Object a : args) stopTicker(a);
                }
            }
            return Spoof.invokeReal(real, m, Spoof.pkgArgs(args, guest, BoxCore.get().hostPackage()));
        }

        private synchronized void startTicker(Object listener) {
            stopTicker(listener);
            Runnable r = new Runnable() {
                @Override public void run() {
                    GuestApp.FakeLocation f = cfg();
                    if (f.on) deliver(listener, build(f));
                    synchronized (H.this) { if (tickers.get(listener) == this) handler.postDelayed(this, 1000); }
                }
            };
            tickers.put(listener, r);
            handler.post(r);
        }

        private synchronized void stopTicker(Object listener) {
            Runnable r = tickers.remove(listener);
            if (r != null) handler.removeCallbacks(r);
        }

        private static boolean hasMethod(Object o, String name) {
            for (Method m : o.getClass().getMethods()) if (m.getName().equals(name)) return true;
            return false;
        }

        private static void call(Object o, String name, Object arg) {
            for (Method m : o.getClass().getMethods()) {
                if (m.getName().equals(name) && m.getParameterTypes().length == 1) {
                    try { m.invoke(o, arg); } catch (Throwable ignored) {}
                    return;
                }
            }
        }

        /** onLocationChanged(Location) on <=30, onLocationChanged(List<Location>, IRemoteCallback) on 31+. */
        private static void deliver(Object listener, Location loc) {
            for (Method m : listener.getClass().getMethods()) {
                if (!m.getName().equals("onLocationChanged")) continue;
                Class<?>[] p = m.getParameterTypes();
                try {
                    if (p.length == 1 && p[0] == Location.class) { m.invoke(listener, loc); return; }
                    if (p.length == 2 && java.util.List.class.isAssignableFrom(p[0])) { m.invoke(listener, Collections.singletonList(loc), null); return; }
                } catch (Throwable ignored) {}
            }
        }
    }
}
