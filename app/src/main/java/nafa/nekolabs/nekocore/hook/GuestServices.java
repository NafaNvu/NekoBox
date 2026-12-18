package nafa.nekolabs.nekocore.hook;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.pm.ServiceInfo;
import android.os.Binder;
import android.os.IBinder;
import nafa.nekolabs.nekocore.core.Diag;
import nafa.nekolabs.nekocore.core.GuestApp;
import nafa.nekolabs.nekocore.core.GuestInstaller;
import nafa.nekolabs.nekocore.core.Reflect;
import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Runs the guest's own Services inside this process. The system does not know them, so the
 * IActivityManager calls that would start/bind/stop them are answered here, and the lifecycle
 * is driven through this process' own ApplicationThread (the same entry points system_server uses).
 */
public final class GuestServices {
    private static final String TAG = "NEKO.Services";
    static final Object NOT_HANDLED = new Object();

    private static final class Rec {
        String name;
        ServiceInfo info;
        final IBinder token = new Binder();
        boolean created, started, bindRequested;
        int startId;
        IBinder binder;
        Intent bindIntent;
        final List<Object> conns = new ArrayList<>();
    }

    private final Context host;
    private final GuestApp app;
    private final Map<String, Rec> byName = new HashMap<>();
    private final Map<IBinder, Rec> byToken = new HashMap<>();
    private Map<String, String> actions; // action -> service class (implicit intents)

    GuestServices(Context host, GuestApp app) { this.host = host; this.app = app; }

    /** @return NOT_HANDLED to let the call go to the real ActivityManager. */
    synchronized Object handle(String n, Object[] args) {
        try {
            switch (n) {
                case "startService": return start(args);
                case "bindService":
                case "bindIsolatedService": return bind(args);
                case "unbindService": return unbind(args);
                case "stopService": return stop(args);
                case "stopServiceToken": return stopToken(args);
                case "publishService": return publish(args);
                case "serviceDoneExecuting":
                case "unbindFinished":
                case "setServiceForeground": return ours(args) ? null : NOT_HANDLED;
                default: return NOT_HANDLED;
            }
        } catch (Throwable t) {
            Diag.e(TAG, n + " failed", t);
            return NOT_HANDLED;
        }
    }

    // ---- operations ----------------------------------------------------------------------

    private Object start(Object[] args) throws Exception {
        Intent it = intent(args);
        Rec r = rec(it);
        if (r == null) return NOT_HANDLED;
        ensureCreated(r);
        r.started = true;
        Object sa = ctor("android.app.ServiceStartArgs", new Class<?>[]{boolean.class, int.class, int.class, Intent.class}, false, ++r.startId, 0, it);
        Object slice = ctor("android.content.pm.ParceledListSlice", new Class<?>[]{List.class}, Collections.singletonList(sa));
        thread("scheduleServiceArgs", r.token, slice);
        return new ComponentName(app.pkg, r.name);
    }

    private Object bind(Object[] args) throws Exception {
        Intent it = intent(args);
        Rec r = rec(it);
        if (r == null) return NOT_HANDLED;
        int ci = connIndex(args);
        if (ci < 0) return NOT_HANDLED;
        Object conn = args[ci];
        ensureCreated(r);
        r.conns.add(conn);
        r.bindIntent = it;
        if (r.binder != null) deliver(conn, r);
        else if (!r.bindRequested) { r.bindRequested = true; thread("scheduleBindService", r.token, it, false, 0); }
        return 1;
    }

    private Object unbind(Object[] args) throws Exception {
        int ci = connIndex(args);
        if (ci < 0) return NOT_HANDLED;
        for (Rec r : new ArrayList<>(byName.values())) {
            if (r.conns.remove(args[ci])) {
                if (r.conns.isEmpty()) {
                    if (r.bindRequested && r.bindIntent != null) thread("scheduleUnbindService", r.token, r.bindIntent);
                    r.bindRequested = false;
                    r.binder = null;
                    if (!r.started) destroy(r);
                }
                return true;
            }
        }
        return NOT_HANDLED;
    }

    private Object stop(Object[] args) throws Exception {
        Rec r = rec(intent(args));
        if (r == null) return NOT_HANDLED;
        if (!r.created) return 0;
        r.started = false;
        if (r.conns.isEmpty()) destroy(r);
        return 1;
    }

    private Object stopToken(Object[] args) throws Exception {
        for (Object a : args) {
            Rec r = a instanceof IBinder ? byToken.get(a) : null;
            if (r != null) { r.started = false; if (r.conns.isEmpty()) destroy(r); return true; }
        }
        return NOT_HANDLED;
    }

    private Object publish(Object[] args) throws Exception {
        for (Object a : args) {
            Rec r = a instanceof IBinder ? byToken.get(a) : null;
            if (r == null) continue;
            for (Object a2 : args) if (a2 instanceof IBinder && a2 != a && !byToken.containsKey(a2)) r.binder = (IBinder) a2;
            if (r.binder != null) for (Object c : new ArrayList<>(r.conns)) deliver(c, r);
            return null;
        }
        return NOT_HANDLED;
    }

    private boolean ours(Object[] args) {
        if (args != null) for (Object a : args) if (a instanceof IBinder && byToken.containsKey(a)) return true;
        return false;
    }

    // ---- helpers -------------------------------------------------------------------------

    private void ensureCreated(Rec r) throws Exception {
        if (r.created) return;
        r.created = true;
        Object compat = Reflect.getStatic(Reflect.cls("android.content.res.CompatibilityInfo"), "DEFAULT_COMPATIBILITY_INFO");
        thread("scheduleCreateService", r.token, r.info, compat, 0);
    }

    private void destroy(Rec r) throws Exception {
        if (!r.created) return;
        thread("scheduleStopService", r.token);
        byName.remove(r.name);
        byToken.remove(r.token);
    }

    private void deliver(Object conn, Rec r) {
        ComponentName cn = new ComponentName(app.pkg, r.name);
        for (Method m : conn.getClass().getMethods()) {
            if (!m.getName().equals("connected")) continue;
            try {
                if (m.getParameterTypes().length == 3) m.invoke(conn, cn, r.binder, false);
                else if (m.getParameterTypes().length == 2) m.invoke(conn, cn, r.binder);
                else continue;
                return;
            } catch (Throwable t) { Diag.e(TAG, "connected() failed", t); }
        }
    }

    private Rec rec(Intent it) throws Exception {
        if (it == null) return null;
        String cls = null;
        ComponentName c = it.getComponent();
        if (c != null) {
            if (c.getPackageName().equals(host.getPackageName())) return null;
            cls = c.getClassName(); // other package names are fine: only classes the guest declares are handled below
        } else if (it.getAction() != null && (it.getPackage() == null || app.pkg.equals(it.getPackage()) || isGoogleName(it.getPackage()))) {
            // microG installed in the sandbox plays the role of com.google.android.gms: intents addressed to the
            // Google package must be answered by the guest's own service, not by the phone's real Play Services.
            if (actions == null) actions = GuestInstaller.serviceActions(app.apk(), app.pkg);
            cls = actions.get(it.getAction());
            if (cls == null && it.getPackage() != null && !app.pkg.equals(it.getPackage()))
                Diag.log(TAG, "no guest service for " + it.getAction() + " (pkg " + it.getPackage() + "); the system will answer", null);
        }
        if (cls == null) return null;
        Rec r = byName.get(cls);
        if (r != null) return r;
        PackageInfo pi = GuestInstaller.packageInfo(host, app, 0);
        if (pi == null || pi.services == null) return null;
        for (ServiceInfo si : pi.services) {
            if (si.name.equals(cls)) {
                r = new Rec();
                r.name = cls;
                r.info = si;
                byName.put(cls, r);
                byToken.put(r.token, r);
                return r;
            }
        }
        return null; // not declared by the guest: let the system answer
    }

    private static boolean isGoogleName(String pkg) { return pkg != null && pkg.startsWith("com.google."); }

    private static Intent intent(Object[] args) {
        if (args != null) for (Object a : args) if (a instanceof Intent) return (Intent) a;
        return null;
    }

    private static int connIndex(Object[] args) {
        if (args == null) return -1;
        for (int i = 0; i < args.length; i++) {
            if (args[i] == null) continue;
            for (Class<?> k : args[i].getClass().getInterfaces()) if (k.getName().equals("android.app.IServiceConnection")) return i;
            for (Class<?> k = args[i].getClass().getSuperclass(); k != null; k = k.getSuperclass())
                for (Class<?> i2 : k.getInterfaces()) if (i2.getName().equals("android.app.IServiceConnection")) return i;
        }
        return -1;
    }

    private static Object ctor(String cls, Class<?>[] types, Object... args) throws Exception {
        Constructor<?> c = Reflect.cls(cls).getDeclaredConstructor(types);
        c.setAccessible(true);
        return c.newInstance(args);
    }

    private void thread(String method, Object... args) throws Exception {
        Object at = Reflect.callStatic(Reflect.cls("android.app.ActivityThread"), "currentActivityThread", new Class<?>[0]);
        Object appThread = Reflect.call(at, "getApplicationThread", new Class<?>[0]);
        for (Method m : appThread.getClass().getDeclaredMethods()) {
            if (m.getName().equals(method) && m.getParameterTypes().length == args.length) {
                m.setAccessible(true);
                m.invoke(appThread, args);
                return;
            }
        }
        throw new NoSuchMethodException("ApplicationThread." + method);
    }
}
