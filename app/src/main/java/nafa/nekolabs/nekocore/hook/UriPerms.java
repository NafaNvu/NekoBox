package nafa.nekolabs.nekocore.hook;

import android.net.Uri;
import nafa.nekolabs.nekocore.core.BoxCore;
import nafa.nekolabs.nekocore.core.Diag;
import java.io.File;
import java.io.FileOutputStream;
import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Persisted URI permissions for guests.
 *
 * Guests and host share one uid, and the folders a guest can pick live in NekoCore's own documents
 * provider, so the system never records a grant for them. Browsers and file managers check
 * getPersistedUriPermissions() after a folder pick and fall back ("chosen folder not accessible")
 * when it is empty. NekoCore therefore keeps its own list of persisted grants, per guest package.
 */
final class UriPerms {
    private static final String TAG = "NEKO.UriPerms";
    private static final Object LOCK = new Object();
    private UriPerms() {}

    static boolean handles(Method m) {
        String n = m.getName();
        return n.equals("takePersistableUriPermission") || n.equals("releasePersistableUriPermission")
                || n.equals("getUriPermissions");
    }

    /** Returns GuestServices.NOT_HANDLED to fall through to the system. */
    static Object handle(Method m, Object[] args, String guest) {
        try {
            String n = m.getName();
            if (n.equals("getUriPermissions")) {
                // (String pkg, boolean incoming, boolean persistedOnly)
                if (args == null || args.length < 3 || !Boolean.TRUE.equals(args[1]) || !Boolean.TRUE.equals(args[2])) return GuestServices.NOT_HANDLED;
                return slice(list(guest));
            }
            Uri uri = null;
            int mode = 0;
            boolean haveMode = false;
            if (args != null) for (Object a : args) {
                if (a instanceof Uri) uri = (Uri) a;
                else if (a instanceof Integer && !haveMode && uri != null) { mode = (Integer) a; haveMode = true; }
            }
            if (uri == null) return GuestServices.NOT_HANDLED;
            if (n.equals("takePersistableUriPermission")) put(guest, uri, mode & 3);
            else remove(guest, uri, mode & 3);
            return m.getReturnType() == void.class ? null : GuestServices.NOT_HANDLED;
        } catch (Throwable t) {
            Diag.log(TAG, "failed: " + t, null);
            return GuestServices.NOT_HANDLED;
        }
    }

    // ---- storage -------------------------------------------------------------------------------

    private static File file() { return new File(BoxCore.get().context().getFilesDir(), "uriperms.json"); }

    private static JSONArray load() {
        try {
            File f = file();
            if (!f.isFile()) return new JSONArray();
            java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream();
            try (java.io.FileInputStream in = new java.io.FileInputStream(f)) {
                byte[] b = new byte[8192];
                for (int k; (k = in.read(b)) > 0; ) bo.write(b, 0, k);
            }
            return new JSONArray(new String(bo.toByteArray(), StandardCharsets.UTF_8));
        } catch (Throwable t) { return new JSONArray(); }
    }

    private static void save(JSONArray a) throws Exception {
        File f = file();
        File tmp = new File(f.getPath() + ".tmp");
        try (FileOutputStream o = new FileOutputStream(tmp)) { o.write(a.toString().getBytes(StandardCharsets.UTF_8)); }
        if (!tmp.renameTo(f)) throw new java.io.IOException("rename " + tmp);
    }

    private static void put(String guest, Uri uri, int mode) throws Exception {
        synchronized (LOCK) {
            JSONArray a = load();
            for (int i = 0; i < a.length(); i++) {
                JSONObject o = a.getJSONObject(i);
                if (guest.equals(o.optString("pkg")) && uri.toString().equals(o.optString("uri"))) {
                    o.put("mode", o.optInt("mode") | mode);
                    save(a);
                    return;
                }
            }
            a.put(new JSONObject().put("pkg", guest).put("uri", uri.toString()).put("mode", mode).put("time", System.currentTimeMillis()));
            save(a);
            Diag.log(TAG, guest + " persisted " + uri + " mode=" + mode, null);
        }
    }

    private static void remove(String guest, Uri uri, int mode) throws Exception {
        synchronized (LOCK) {
            JSONArray a = load(), out = new JSONArray();
            for (int i = 0; i < a.length(); i++) {
                JSONObject o = a.getJSONObject(i);
                if (guest.equals(o.optString("pkg")) && uri.toString().equals(o.optString("uri"))) {
                    int left = o.optInt("mode") & ~mode;
                    if (left == 0) continue;
                    o.put("mode", left);
                }
                out.put(o);
            }
            save(out);
        }
    }

    private static List<Object> list(String guest) throws Exception {
        List<Object> r = new ArrayList<>();
        Constructor<?> c = android.content.UriPermission.class.getDeclaredConstructor(Uri.class, int.class, long.class);
        c.setAccessible(true);
        synchronized (LOCK) {
            JSONArray a = load();
            for (int i = 0; i < a.length(); i++) {
                JSONObject o = a.getJSONObject(i);
                if (guest.equals(o.optString("pkg")))
                    r.add(c.newInstance(Uri.parse(o.getString("uri")), o.optInt("mode"), o.optLong("time")));
            }
        }
        return r;
    }

    private static Object slice(List<Object> l) throws Exception {
        Class<?> k = Class.forName("android.content.pm.ParceledListSlice");
        Constructor<?> c = k.getDeclaredConstructor(List.class);
        c.setAccessible(true);
        return c.newInstance(l);
    }
}
