package dev.nekobox.hook;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;

/** Shared bits for dynamic-proxy hooks. */
final class Spoof {
    private Spoof() {}

    /** The system only knows the host package for our uid, so guest -> host in every String arg. */
    static Object[] pkgArgs(Object[] args, String guest, String host) {
        if (args == null) return null;
        Object[] a = args.clone();
        for (int i = 0; i < a.length; i++) if (guest.equals(a[i])) a[i] = host;
        return a;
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
