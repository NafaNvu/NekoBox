package dev.nekobox.hook;

import android.content.Context;
import android.content.Intent;
import android.content.IntentSender;
import android.content.pm.PackageInstaller;
import android.os.Binder;
import android.os.ParcelFileDescriptor;
import android.system.Os;
import android.system.OsConstants;
import dev.nekobox.core.BoxCore;
import dev.nekobox.core.Diag;
import dev.nekobox.core.GuestApp;
import dev.nekobox.core.GuestInstaller;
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
 * PackageInstaller for guests: sessions are staged in the host cache and committed INTO NekoBox
 * (GuestInstaller), never to the real system. The status IntentSender is answered locally.
 */
final class GuestInstallerHook extends Spoof.H {
    private static final String TAG = "NEKO.PkgInstaller";
    private static final Map<Integer, File> SESSIONS = new HashMap<>();
    private static int nextId = 900000;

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
        switch (n) {
            case "createSession": {
                int id;
                synchronized (SESSIONS) {
                    id = nextId++;
                    File d = new File(host.getCacheDir(), "nbsess/" + id);
                    d.mkdirs();
                    SESSIONS.put(id, d);
                }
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
                if (ours) return null;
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
                            // On this Android the bridge hands out a raw FileDescriptor; PackageInstallerSession wraps it.
                            java.lang.reflect.Constructor<ParcelFileDescriptor> c = ParcelFileDescriptor.class.getDeclaredConstructor(java.io.FileDescriptor.class);
                            c.setAccessible(true);
                            return c.newInstance((java.io.FileDescriptor) sock);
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
                case "abandon": synchronized (SESSIONS) { SESSIONS.remove(id); } deleteRec(dir); return null;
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
                Diag.i(TAG, "session " + id + " installed into NekoBox: " + g.pkg);
                result = status(PackageInstaller.STATUS_SUCCESS, "INSTALL_SUCCEEDED", g.pkg, id);
            } catch (Throwable t) {
                Diag.e(TAG, "session " + id + " failed", t);
                result = status(PackageInstaller.STATUS_FAILURE, String.valueOf(t.getMessage()), null, id);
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
