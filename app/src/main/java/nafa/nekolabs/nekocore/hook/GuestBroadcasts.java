package nafa.nekolabs.nekocore.hook;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.IntentSender;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageInfo;
import android.os.Bundle;
import android.os.IBinder;
import android.os.IInterface;
import nafa.nekolabs.nekocore.core.Diag;
import nafa.nekolabs.nekocore.core.GuestApp;
import nafa.nekolabs.nekocore.core.GuestInstaller;
import nafa.nekolabs.nekocore.core.Reflect;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;

/**
 * Broadcasts aimed at the guest itself (explicit component, or setPackage(guest)) cannot go through the
 * real system: it does not know the guest's receivers. They are delivered inside this process instead,
 * to the dynamic receivers the guest registered and to its manifest receivers.
 */
final class GuestBroadcasts {
    private static final String TAG = "NEKO.Broadcast";
    private static GuestApp app;
    private static Context host;
    private static final List<Object[]> RECEIVERS = new ArrayList<>(); // {IIntentReceiver, IntentFilter}
    private static final Map<IBinder, Object[]> SENDERS = new WeakHashMap<>(); // IIntentSender binder -> {Intent[]}
    private static Map<String, List<String>> manifestActions;

    private GuestBroadcasts() {}

    static void init(GuestApp a, Context h) { app = a; host = h; }

    static GuestApp app() { return app; }

    private static boolean implementsName(Class<?> c, String name) {
        for (; c != null; c = c.getSuperclass()) {
            for (Class<?> i : c.getInterfaces()) if (i.getName().equals(name) || implementsName(i, name)) return true;
        }
        return false;
    }

    private static boolean targets(Intent it) {
        ComponentName c = it.getComponent();
        if (c != null) return app.pkg.equals(c.getPackageName());
        return app.pkg.equals(it.getPackage());
    }

    /** @return NOT_HANDLED to let the real system see the call. */
    static synchronized Object handle(String n, Object[] args) {
        if (args == null || app == null) return GuestServices.NOT_HANDLED;
        switch (n) {
            case "registerReceiver": case "registerReceiverWithFeature": {
                Object r = null; IntentFilter f = null;
                for (Object a : args) {
                    if (a instanceof IntentFilter) f = (IntentFilter) a;
                    else if (a != null && implementsName(a.getClass(), "android.content.IIntentReceiver")) r = a;
                }
                if (r != null && f != null) RECEIVERS.add(new Object[]{r, f});
                return GuestServices.NOT_HANDLED;
            }
            case "unregisterReceiver": {
                for (Object a : args) if (a != null) RECEIVERS.removeIf(x -> x[0] == a);
                return GuestServices.NOT_HANDLED;
            }
            case "broadcastIntent": case "broadcastIntentWithFeature": {
                for (Object a : args) {
                    if (a instanceof Intent && targets((Intent) a)) { deliver((Intent) a); return 0; } // BROADCAST_SUCCESS
                }
                return GuestServices.NOT_HANDLED;
            }
            default: return GuestServices.NOT_HANDLED;
        }
    }

    /** Remember PendingIntent.getBroadcast targets so IntentSender.sendIntent can be answered locally. */
    static synchronized void after(String n, Object[] args, Object res) {
        if (app == null || res == null || args == null) return;
        if (!n.equals("getIntentSender") && !n.equals("getIntentSenderWithFeature")) return;
        try {
            Integer type = null; Intent[] its = null;
            for (Object a : args) {
                if (type == null && a instanceof Integer) type = (Integer) a;
                if (a instanceof Intent[]) its = (Intent[]) a;
            }
            if (type == null || type != 1 || its == null || its.length == 0) return; // 1 = broadcast
            if (!targets(its[its.length - 1])) return;
            SENDERS.put(((IInterface) res).asBinder(), new Object[]{its});
        } catch (Throwable t) { Diag.log(TAG, "after " + n + ": " + t, null); }
    }

    /** Fire an IntentSender (e.g. an install-status PendingIntent). Local delivery first, the system otherwise. */
    static void send(IntentSender s, Intent fill) {
        try {
            Method gt = IntentSender.class.getDeclaredMethod("getTarget");
            gt.setAccessible(true);
            IBinder b = ((IInterface) gt.invoke(s)).asBinder();
            Object[] info;
            synchronized (GuestBroadcasts.class) { info = SENDERS.get(b); }
            if (info != null) {
                Intent[] its = (Intent[]) info[0];
                Intent merged = new Intent(its[its.length - 1]);
                merged.putExtras(fill);
                deliver(merged);
                return;
            }
        } catch (Throwable t) { Diag.log(TAG, "send local: " + t, null); }
        try { s.sendIntent(host, 0, fill, null, null); } catch (Throwable t) { Diag.log(TAG, "send: " + t, null); }
    }

    static void deliver(Intent it) {
        int n = 0;
        try {
            List<Object[]> snapshot;
            synchronized (GuestBroadcasts.class) { snapshot = new ArrayList<>(RECEIVERS); }
            if (it.getComponent() == null) {
                for (Object[] r : snapshot) {
                    IntentFilter f = (IntentFilter) r[1];
                    if (f.match(host.getContentResolver(), it, false, TAG) >= 0 && performReceive(r[0], new Intent(it))) n++;
                }
            }
            for (ActivityInfo ai : manifestTargets(it)) { if (scheduleReceiver(new Intent(it), ai)) n++; }
        } catch (Throwable t) { Diag.e(TAG, "deliver " + it, t); }
        Diag.log(TAG, "local broadcast " + it.getAction() + " -> " + n + " receiver(s)", null);
    }

    private static boolean performReceive(Object receiver, Intent it) {
        for (Method m : receiver.getClass().getMethods()) {
            if (!m.getName().equals("performReceive")) continue;
            try {
                Class<?>[] ts = m.getParameterTypes();
                Object[] a = new Object[ts.length];
                for (int i = 0; i < ts.length; i++) {
                    a[i] = ts[i] == Intent.class ? it : ts[i] == int.class ? (Object) 0 : ts[i] == boolean.class ? (Object) false : null;
                }
                m.invoke(receiver, a);
                return true;
            } catch (Throwable t) { Diag.log(TAG, "performReceive: " + t, null); }
        }
        return false;
    }

    private static List<ActivityInfo> manifestTargets(Intent it) throws Exception {
        List<ActivityInfo> out = new ArrayList<>();
        PackageInfo pi = GuestInstaller.packageInfo(host, app, 0);
        if (pi == null || pi.receivers == null) return out;
        ComponentName c = it.getComponent();
        if (c != null) {
            for (ActivityInfo ai : pi.receivers) if (ai.name.equals(c.getClassName())) out.add(ai);
            return out;
        }
        if (it.getAction() == null) return out;
        if (manifestActions == null) manifestActions = GuestInstaller.componentActions(app.apk(), app.pkg, "receiver");
        List<String> names = manifestActions.get(it.getAction());
        if (names != null) for (ActivityInfo ai : pi.receivers) if (names.contains(ai.name)) out.add(ai);
        return out;
    }

    private static boolean scheduleReceiver(Intent it, ActivityInfo info) throws Exception {
        Object at = Reflect.callStatic(Reflect.cls("android.app.ActivityThread"), "currentActivityThread", new Class<?>[0]);
        Object appThread = Reflect.call(at, "getApplicationThread", new Class<?>[0]);
        Object compat = Reflect.getStatic(Reflect.cls("android.content.res.CompatibilityInfo"), "DEFAULT_COMPATIBILITY_INFO");
        for (Method m : appThread.getClass().getDeclaredMethods()) {
            if (!m.getName().equals("scheduleReceiver")) continue;
            Class<?>[] ts = m.getParameterTypes();
            Object[] a = new Object[ts.length];
            for (int i = 0; i < ts.length; i++) {
                a[i] = ts[i] == Intent.class ? it : ts[i] == ActivityInfo.class ? info
                        : ts[i].getName().equals("android.content.res.CompatibilityInfo") ? compat
                        : ts[i] == int.class ? (Object) 0 : ts[i] == boolean.class ? (Object) false : (Object) null;
            }
            m.setAccessible(true);
            m.invoke(appThread, a);
            return true;
        }
        return false;
    }
}
