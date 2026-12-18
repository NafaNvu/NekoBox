package nafa.nekolabs.nekocore.core;

import android.util.Log;
import java.lang.reflect.Field;
import java.lang.reflect.Method;

/** Reflection helpers + hidden-API exemption. */
public final class Reflect {
    private static final String TAG = "NEKO.Reflect";
    private Reflect() {}

    /** "Meta reflection": ask VMRuntime (reached through reflection on reflection) to exempt everything. */
    private static volatile boolean exempted;

    public static synchronized void exemptHiddenApis() {
        if (exempted) return;
        exempted = true;
        try { // robust path (Unsafe based), works on newer Android where meta-reflection is closed
            if (org.lsposed.hiddenapibypass.HiddenApiBypass.addHiddenApiExemptions("L")) return;
        } catch (Throwable ignored) {}
        try {
            Method forName = Class.class.getDeclaredMethod("forName", String.class);
            Method getDeclaredMethod = Class.class.getDeclaredMethod("getDeclaredMethod", String.class, Class[].class);
            Class<?> vmRuntime = (Class<?>) forName.invoke(null, "dalvik.system.VMRuntime");
            Method getRuntime = (Method) getDeclaredMethod.invoke(vmRuntime, "getRuntime", null);
            Method setExempt = (Method) getDeclaredMethod.invoke(vmRuntime, "setHiddenApiExemptions", new Class[]{String[].class});
            Object rt = getRuntime.invoke(null);
            setExempt.invoke(rt, (Object) new String[]{"L"});
        } catch (Throwable t) {
            Log.w(TAG, "hidden api exemption failed (newer Android?)", t);
        }
    }

    public static Class<?> cls(String n) throws ClassNotFoundException { return Class.forName(n); }

    public static Field field(Class<?> c, String name) throws NoSuchFieldException {
        for (Class<?> k = c; k != null; k = k.getSuperclass()) {
            try {
                Field f = k.getDeclaredField(name);
                f.setAccessible(true);
                return f;
            } catch (NoSuchFieldException ignored) {}
        }
        throw new NoSuchFieldException(c.getName() + "#" + name);
    }

    public static Object get(Object o, String name) throws Exception { return field(o.getClass(), name).get(o); }
    public static Object getStatic(Class<?> c, String name) throws Exception { return field(c, name).get(null); }
    public static void set(Object o, String name, Object v) throws Exception { field(o.getClass(), name).set(o, v); }
    public static void setStatic(Class<?> c, String name, Object v) throws Exception { field(c, name).set(null, v); }

    public static Object call(Object o, String name, Class<?>[] types, Object... args) throws Exception {
        for (Class<?> k = o.getClass(); k != null; k = k.getSuperclass()) {
            try {
                Method m = k.getDeclaredMethod(name, types);
                m.setAccessible(true);
                return m.invoke(o, args);
            } catch (NoSuchMethodException ignored) {}
        }
        throw new NoSuchMethodException(name);
    }

    public static Object callStatic(Class<?> c, String name, Class<?>[] types, Object... args) throws Exception {
        Method m = c.getDeclaredMethod(name, types);
        m.setAccessible(true);
        return m.invoke(null, args);
    }
}
