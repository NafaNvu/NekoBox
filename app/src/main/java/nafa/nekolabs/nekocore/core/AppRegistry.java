package nafa.nekolabs.nekocore.core;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * File-backed registry (registry.json). Every stub process reads it fresh, so the host UI
 * and the guest processes never need IPC for configuration.
 */
public final class AppRegistry {
    private final File file;

    AppRegistry(File dir) { this.file = new File(dir, "registry.json"); }

    private synchronized JSONObject read() {
        try (FileInputStream in = new FileInputStream(file)) {
            byte[] b = new byte[(int) file.length()];
            int n = 0;
            while (n < b.length) { int r = in.read(b, n, b.length - n); if (r < 0) break; n += r; }
            return new JSONObject(new String(b, 0, n, StandardCharsets.UTF_8));
        } catch (Exception e) {
            return new JSONObject();
        }
    }

    private synchronized void write(JSONObject o) {
        try {
            File tmp = new File(file.getPath() + ".tmp");
            try (FileOutputStream out = new FileOutputStream(tmp)) { out.write(o.toString().getBytes(StandardCharsets.UTF_8)); }
            if (!tmp.renameTo(file)) throw new java.io.IOException("rename failed");
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    private static JSONObject sub(JSONObject root, String k) throws Exception {
        JSONObject s = root.optJSONObject(k);
        if (s == null) { s = new JSONObject(); root.put(k, s); }
        return s;
    }

    public synchronized List<GuestApp> apps() {
        List<GuestApp> out = new ArrayList<>();
        JSONObject apps = read().optJSONObject("apps");
        if (apps == null) return out;
        for (Iterator<String> it = apps.keys(); it.hasNext(); ) {
            String k = it.next();
            out.add(new GuestApp(k, apps.optJSONObject(k)));
        }
        return out;
    }

    public synchronized GuestApp get(String pkg) {
        JSONObject a = read().optJSONObject("apps");
        JSONObject r = a == null ? null : a.optJSONObject(pkg);
        return r == null ? null : new GuestApp(pkg, r);
    }

    public synchronized void put(String pkg, String label, String apk, String lib) {
        try {
            JSONObject root = read();
            JSONObject apps = sub(root, "apps");
            JSONObject a = apps.optJSONObject(pkg);
            if (a == null) a = new JSONObject();
            a.put("label", label).put("apk", apk).put("lib", lib);
            apps.put(pkg, a);
            write(root);
        } catch (Exception e) { throw new RuntimeException(e); }
    }

    /** Generic per-app setter, e.g. update("com.x", "sharedMode", 2). */
    public synchronized void update(String pkg, String key, Object value) {
        try {
            JSONObject root = read();
            JSONObject a = sub(root, "apps").optJSONObject(pkg);
            if (a == null) return;
            a.put(key, value);
            write(root);
        } catch (Exception e) { throw new RuntimeException(e); }
    }

    public void setFake(String pkg, GuestApp.FakeLocation f) {
        try { update(pkg, "fake", f.toJson()); } catch (Exception e) { throw new RuntimeException(e); }
    }

    public void setPassthrough(String pkg, List<String> rels) { update(pkg, "passthrough", new JSONArray(rels)); }

    public synchronized void remove(String pkg) {
        try {
            JSONObject root = read();
            sub(root, "apps").remove(pkg);
            write(root);
        } catch (Exception e) { throw new RuntimeException(e); }
    }

    // ---- stub process slots -------------------------------------------------------------
    public synchronized String slotOwner(int slot) { return read().optJSONObject("slots") == null ? null : read().optJSONObject("slots").optString("" + slot, null); }

    public synchronized void setSlotOwner(int slot, String pkg) {
        try { JSONObject root = read(); sub(root, "slots").put("" + slot, pkg); write(root); } catch (Exception e) { throw new RuntimeException(e); }
    }

    public synchronized int slotOf(String pkg, int slots) {
        for (int i = 0; i < slots; i++) if (pkg.equals(slotOwner(i))) return i;
        for (int i = 0; i < slots; i++) if (slotOwner(i) == null) return i;
        return 0; // all taken: caller kills the previous owner
    }

    // ---- Xposed modules -----------------------------------------------------------------
    public synchronized List<String[]> modules() { // {pkg, apk, enabled}
        List<String[]> out = new ArrayList<>();
        JSONObject m = read().optJSONObject("modules");
        if (m == null) return out;
        for (Iterator<String> it = m.keys(); it.hasNext(); ) {
            String k = it.next();
            JSONObject o = m.optJSONObject(k);
            out.add(new String[]{k, o.optString("apk"), String.valueOf(o.optBoolean("enabled", true))});
        }
        return out;
    }

    public synchronized void putModule(String pkg, String apk, boolean enabled) {
        try { JSONObject root = read(); sub(root, "modules").put(pkg, new JSONObject().put("apk", apk).put("enabled", enabled)); write(root); }
        catch (Exception e) { throw new RuntimeException(e); }
    }

    public synchronized void removeModule(String pkg) {
        try { JSONObject root = read(); sub(root, "modules").remove(pkg); write(root); } catch (Exception e) { throw new RuntimeException(e); }
    }
}
