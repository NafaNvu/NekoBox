package nafa.nekolabs.nekocore.hook;

import android.content.Context;
import android.content.Intent;
import android.content.IntentSender;
import android.content.pm.PackageInstaller;
import android.os.Binder;
import android.os.ParcelFileDescriptor;
import android.system.Os;
import android.system.OsConstants;
import nafa.nekolabs.nekocore.core.BoxCore;
import nafa.nekolabs.nekocore.core.Diag;
import nafa.nekolabs.nekocore.core.GuestApp;
import nafa.nekolabs.nekocore.core.GuestInstaller;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * PackageInstaller for guests: sessions are staged in the host cache and committed INTO NekoCore
 * (GuestInstaller), never to the real system. The status IntentSender is answered locally.
 */
final class GuestInstallerHook extends Spoof.H {
    private static final String TAG = "NEKO.PkgInstaller";
    private static final Map<Integer, File> SESSIONS = new HashMap<>();
    private static int nextId = 900000;
    private static final List<Object> CALLBACKS = new ArrayList<>();

    private final Context host;
    private final String guest, hostPkg;

    private GuestInstallerHook(Object real, Context host, String guest, String hostPkg) {
        super(real); this.host = host; this.guest = guest; this.hostPkg = hostPkg;
    }

    static Object wrap(Class<?> iface, Object real, Context host, GuestApp app, String hostPkg) {
        return Proxy.newProxyInstance(iface.getClassLoader(), new Class<?>[]{iface}, new GuestInstallerHook(real, host, app.pkg, hostPkg));
    }

    private static Object def(Class<?> r) {
        if (r == boolean.class) return false;
        if (r == int.class) return 0;
        if (r == long.class) return 0L;
        if (r == float.class) return 0f;
        return null;
    }

    @Override public Object invoke(Object proxy, Method m, Object[] args) throws Throwable {
        String n = m.getName();
        Diag.log(TAG, "installer." + n, null);
        switch (n) {
            case "registerCallback": {
                if (args != null && args.length > 0 && args[0] != null) synchronized (CALLBACKS) { CALLBACKS.add(args[0]); }
                return null;
            }
            case "unregisterCallback": {
                if (args != null && args.length > 0) synchronized (CALLBACKS) { CALLBACKS.remove(args[0]); }
                return null;
            }
            case "getMySessions": case "getAllSessions": {
                List<Object> infos = new ArrayList<>();
                synchronized (SESSIONS) { for (int id : SESSIONS.keySet()) { Object i = info(id); if (i != null) infos.add(i); } }
                return Class.forName("android.content.pm.ParceledListSlice").getConstructor(List.class).newInstance(infos);
            }
            case "createSession": {
                int id;
                synchronized (SESSIONS) {
                    id = nextId++;
                    File d = new File(host.getCacheDir(), "nbsess/" + id);
                    d.mkdirs();
                    SESSIONS.put(id, d);
                }
                notifyCallbacks("onSessionCreated", id);
                notifyCallbacks("onSessionActiveChanged", id, true);
                return id;
            }
            case "openSession": {
                File d; synchronized (SESSIONS) { d = SESSIONS.get((Integer) args[0]); }
                if (d != null) return session((Integer) args[0], d, m.getReturnType());
                break;
            }
            case "abandonSession": {
                File d; synchronized (SESSIONS) { d = SESSIONS.remove((Integer) args[0]); }
                if (d != null) { deleteRec(d); return null; }
                break;
            }
            case "getSessionInfo": {
                boolean ours; synchronized (SESSIONS) { ours = SESSIONS.containsKey((Integer) args[0]); }
                if (ours) return info((Integer) args[0]);
                break;
            }
            case "uninstall": {
                String pkg = null; IntentSender s = null;
                for (Object a : args) {
                    if (a instanceof IntentSender) s = (IntentSender) a;
                    else if (a != null && a.getClass().getName().equals("android.content.pm.VersionedPackage"))
                        pkg = (String) a.getClass().getMethod("getPackageName").invoke(a);
                }
                if (pkg != null && BoxCore.get().registry().get(pkg) != null) {
                    GuestInstaller.uninstall(pkg);
                    if (s != null) GuestBroadcasts.send(s, status(PackageInstaller.STATUS_SUCCESS, "DELETE_SUCCEEDED", pkg, -1));
                    return null;
                }
                break;
            }
            default: break;
        }
        return Spoof.invokeReal(real, m, Spoof.pkgArgs(args, guest, hostPkg));
    }

    private static void notifyCallbacks(String method, Object... a) {
        List<Object> cbs; synchronized (CALLBACKS) { cbs = new ArrayList<>(CALLBACKS); }
        for (Object cb : cbs) {
            for (Method m : cb.getClass().getMethods()) {
                if (!m.getName().equals(method) || m.getParameterTypes().length != a.length) continue;
                try { m.invoke(cb, a); } catch (Throwable t) { Diag.log(TAG, "callback " + method + ": " + t, null); }
                break;
            }
        }
    }

    private Object info(int id) {
        try {
            java.lang.reflect.Constructor<PackageInstaller.SessionInfo> c = PackageInstaller.SessionInfo.class.getDeclaredConstructor();
            c.setAccessible(true);
            PackageInstaller.SessionInfo si = c.newInstance();
            String[] names = {"sessionId", "installerPackageName", "active", "progress", "mode"};
            Object[] vals = {id, guest, true, 0f, 1};
            for (int i = 0; i < names.length; i++) {
                try { java.lang.reflect.Field f = PackageInstaller.SessionInfo.class.getDeclaredField(names[i]); f.setAccessible(true); f.set(si, vals[i]); }
                catch (Throwable ignored) {}
            }
            return si;
        } catch (Throwable t) { Diag.log(TAG, "SessionInfo: " + t, null); return null; }
    }

    private static Intent status(int code, String msg, String pkg, int session) {
        Intent i = new Intent();
        i.putExtra(PackageInstaller.EXTRA_STATUS, code);
        i.putExtra(PackageInstaller.EXTRA_STATUS_MESSAGE, msg);
        if (pkg != null) i.putExtra(PackageInstaller.EXTRA_PACKAGE_NAME, pkg);
        i.putExtra(PackageInstaller.EXTRA_SESSION_ID, session);
        return i;
    }

    private Object session(final int id, final File dir, Class<?> ignoredIface) throws Exception {
        Class<?> iface = Class.forName("android.content.pm.IPackageInstallerSession");
        final Binder binder = new Binder();
        return Proxy.newProxyInstance(iface.getClassLoader(), new Class<?>[]{iface}, (p, m, a) -> {
            if (!m.getName().equals("asBinder")) Diag.log(TAG, "session" + id + "." + m.getName(), null);
            switch (m.getName()) {
                case "asBinder": return binder;
                case "openWrite": {
                    File f = new File(dir, safe((String) a[0]));
                    java.io.FileDescriptor fd = Os.open(f.getPath(), OsConstants.O_RDWR | OsConstants.O_CREAT, 0644);
                    long off = (Long) a[1];
                    if (off > 0) Os.lseek(fd, off, OsConstants.SEEK_SET);
                    try {
                        // PackageInstaller.Session talks to a FileBridge socket (write/fsync/close commands):
                        // run the framework's own bridge server on our staging file.
                        Class<?> fb;
                        try { fb = Class.forName("android.os.FileBridge"); }
                        catch (ClassNotFoundException e1) { fb = Class.forName("com.android.internal.os.FileBridge"); }
                        Object bridge = fb.getConstructor().newInstance();
                        fb.getMethod("setTargetFile", java.io.FileDescriptor.class).invoke(bridge, fd);
                        ((Thread) bridge).start();
                        Object sock = fb.getMethod("getClientSocket").invoke(bridge);
                        if (sock instanceof java.io.FileDescriptor) {
                            // The system gives the client a dup'ed copy (separate process). Here both ends share one
                            // process, and the bridge closes its own fd right after acking CMD_CLOSE, which would abort
                            // the client's pending read ("read interrupted"). So hand out an independent dup.
                            return ParcelFileDescriptor.dup((java.io.FileDescriptor) sock);
                        }
                        return sock;
                    } catch (Throwable t) {
                        Diag.log(TAG, "FileBridge unavailable, using a plain fd: " + t, null);
                        Os.close(fd);
                        ParcelFileDescriptor pfd = ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_WRITE | ParcelFileDescriptor.MODE_CREATE);
                        if (off > 0) Os.lseek(pfd.getFileDescriptor(), off, OsConstants.SEEK_SET);
                        return pfd;
                    }
                }
                case "write": {
                    File f = new File(dir, safe((String) a[0]));
                    try (ParcelFileDescriptor src = (ParcelFileDescriptor) a[3];
                         InputStream in = new FileInputStream(src.getFileDescriptor());
                         java.io.RandomAccessFile out = new java.io.RandomAccessFile(f, "rw")) {
                        out.seek((Long) a[1]);
                        byte[] buf = new byte[65536];
                        for (int r; (r = in.read(buf)) > 0; ) out.write(buf, 0, r);
                    }
                    return null;
                }
                case "openRead": return ParcelFileDescriptor.open(new File(dir, safe((String) a[0])), ParcelFileDescriptor.MODE_READ_ONLY);
                case "getNames": { String[] n = dir.list(); return n == null ? new String[0] : n; }
                case "removeSplit": new File(dir, safe((String) a[0])).delete(); return null;
                case "abandon": synchronized (SESSIONS) { SESSIONS.remove(id); } deleteRec(dir); notifyCallbacks("onSessionFinished", id, false); return null;
                case "commit": {
                    IntentSender s = null;
                    for (Object x : a) if (x instanceof IntentSender) s = (IntentSender) x;
                    commit(id, dir, s);
                    return null;
                }
                case "getParentSessionId": return -1;
                case "getChildSessionIds": return new int[0];
                default: return def(m.getReturnType());
            }
        });
    }

    private void commit(final int id, final File dir, final IntentSender sender) {
        new Thread(() -> {
            Intent result;
            try {
                File[] fs = dir.listFiles();
                if (fs == null || fs.length == 0) throw new java.io.IOException("Nothing staged");
                File base = null;
                List<File> splits = new ArrayList<>();
                for (File f : fs) if (f.getName().equals("base.apk")) base = f;
                for (File f : fs) { if (f == base) continue; if (base == null) base = f; else splits.add(f); }
                String[] sp = new String[splits.size()], names = new String[splits.size()];
                for (int i = 0; i < sp.length; i++) { sp[i] = splits.get(i).getPath(); names[i] = splits.get(i).getName().replace(".apk", ""); }
                GuestApp g = GuestInstaller.installApk(host, base, sp, names);
                Diag.i(TAG, "session " + id + " installed into NekoCore: " + g.pkg);
                result = status(PackageInstaller.STATUS_SUCCESS, "INSTALL_SUCCEEDED", g.pkg, id);
                notifyCallbacks("onSessionProgressChanged", id, 1f);
                notifyCallbacks("onSessionFinished", id, true);
            } catch (Throwable t) {
                Diag.e(TAG, "session " + id + " failed", t);
                result = status(PackageInstaller.STATUS_FAILURE, String.valueOf(t.getMessage()), null, id);
                notifyCallbacks("onSessionFinished", id, false);
            } finally {
                synchronized (SESSIONS) { SESSIONS.remove(id); }
                deleteRec(dir);
            }
            if (sender != null) GuestBroadcasts.send(sender, result);
        }, "nb-install-" + id).start();
    }

    private static String safe(String n) {
        String b = n == null ? "base.apk" : n.replace("/", "_");
        return b.endsWith(".apk") || b.isEmpty() ? (b.isEmpty() ? "base.apk" : b) : b + ".apk";
    }

    private static void deleteRec(File f) {
        File[] c = f.listFiles();
        if (c != null) for (File x : c) deleteRec(x);
        f.delete();
    }
}
