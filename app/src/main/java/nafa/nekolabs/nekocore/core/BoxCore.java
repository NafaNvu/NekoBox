package nafa.nekolabs.nekocore.core;

import android.app.ActivityManager;
import android.content.Context;
import android.content.Intent;
import android.os.Process;
import nafa.nekolabs.nekocore.proxy.ProxyActivity;
import java.io.File;
import java.util.List;

/** Singleton shared by the host UI process and every stub process (:p0..:p4). */
public final class BoxCore {
    public static final int SLOTS = 5;
    public static final int USER = 0;
    private static BoxCore I;

    private final Context host;
    private final File root;
    private final AppRegistry registry;
    private volatile int slot = -1; // >=0 only inside a stub process

    private BoxCore(Context host) {
        this.host = host;
        this.root = host.getFilesDir();
        this.registry = new AppRegistry(root);
    }

    public static synchronized void attach(Context base) {
        if (I == null) I = new BoxCore(base);
    }

    public static BoxCore get() {
        if (I == null) throw new IllegalStateException("BoxCore.attach() not called");
        return I;
    }

    public Context context() { return host; }
    public String hostPackage() { return host.getPackageName(); }
    public AppRegistry registry() { return registry; }
    public int currentSlot() { return slot; }
    void setSlot(int s) { slot = s; }

    public File appDir(String pkg) { return new File(root, "apps/" + pkg); }

    /** Everything a guest owns: data/, data_de/, sdcard/. Deleting this wipes the guest. */
    /** The one NekoCore-wide "phone storage" every guest sees as /sdcard (app-specific Android/ dirs stay per-app). */
    public synchronized File sharedStorage() {
        if (sharedDir != null) return sharedDir;
        File legacy = new File(root, "storage/emulated/" + USER);
        File d = legacy;
        try {
            // Android/data/<pkg>/storage/emulated/10: visible to file managers, needs no permission, and is
            // removed together with the app.
            File ext = host.getExternalFilesDir(null);
            File appExt = ext == null ? null : ext.getParentFile();
            if (appExt != null) {
                File cand = new File(appExt, "storage/emulated/10");
                if (cand.isDirectory() || cand.mkdirs()) d = cand;
            }
        } catch (Throwable t) { Diag.log("NEKO.Storage", "external storage unavailable: " + t, null); }
        if (!d.equals(legacy) && legacy.isDirectory()) {
            String[] have = d.list();
            if (have == null || have.length == 0) {
                try { copyTree(legacy, d); deleteTree(legacy); }
                catch (Throwable t) { Diag.log("NEKO.Storage", "migrating old storage: " + t, null); }
            }
        }
        for (String n : new String[]{"DCIM", "Download", "Pictures", "Movies", "Music", "Documents", "Podcasts", "Ringtones", "Alarms", "Notifications"})
            new File(d, n).mkdirs();
        sharedDir = d;
        return d;
    }

    private File sharedDir;

    private static void copyTree(File from, File to) throws java.io.IOException {
        if (from.isDirectory()) {
            to.mkdirs();
            File[] kids = from.listFiles();
            if (kids != null) for (File k : kids) copyTree(k, new File(to, k.getName()));
        } else {
            try (java.io.InputStream in = new java.io.FileInputStream(from); java.io.OutputStream out = new java.io.FileOutputStream(to)) {
                byte[] b = new byte[64 * 1024];
                for (int n; (n = in.read(b)) > 0; ) out.write(b, 0, n);
            }
        }
    }

    private static void deleteTree(File f) {
        File[] kids = f.listFiles();
        if (kids != null) for (File k : kids) deleteTree(k);
        f.delete();
    }

    // ---- where guests keep their private data ------------------------------------------------------
    // Private (default): inside NekoCore's internal storage, invisible to file managers without root.
    // Visible: Android/data/<pkg>/virtual/..., browsable with a file manager on a phone without root.

    // ---- simple on/off switches shared with guest processes (same uid, same files dir) -------------

    public boolean flag(String name) { return new File(root, "flag_" + name).exists(); }

    public void setFlag(String name, boolean on) {
        File f = new File(root, "flag_" + name);
        if (on) { try { f.createNewFile(); } catch (java.io.IOException ignored) {} } else f.delete();
    }

    private File dataFlag() { return new File(root, "data_visible"); }

    public boolean dataVisible() { return dataFlag().exists(); }

    public void setDataVisible(boolean visible) {
        if (visible) { try { dataFlag().createNewFile(); } catch (java.io.IOException ignored) {} }
        else dataFlag().delete();
    }

    private File externalBase() {
        try {
            File ext = host.getExternalFilesDir(null);
            File parent = ext == null ? null : ext.getParentFile();
            if (parent != null && (parent.isDirectory() || parent.mkdirs())) return parent;
        } catch (Throwable ignored) {}
        return root;
    }

    public File virtualRoot(String pkg) {
        return new File(dataVisible() ? externalBase() : root, "virtual/" + USER + "/" + pkg);
    }

    /** Moves a guest's data to wherever the current setting wants it (done by the host, before launch). */
    public synchronized void migrateData(String pkg) {
        File want = virtualRoot(pkg);
        File other = new File(dataVisible() ? root : externalBase(), "virtual/" + USER + "/" + pkg);
        if (want.equals(other) || !other.isDirectory()) return;
        try {
            copyTree(other, want);
            deleteTree(other);
            Diag.log("NEKO.Storage", pkg + ": data moved to " + want, null);
        } catch (Throwable t) { Diag.log("NEKO.Storage", pkg + ": moving data failed: " + t, null); }
    }

    public void launch(String pkg) throws Exception {
        GuestApp app = registry.get(pkg);
        if (app == null) throw new IllegalArgumentException("not installed in sandbox: " + pkg);
        String launcher = GuestInstaller.findLauncher(app.apk(), pkg);
        if (launcher == null) throw new IllegalStateException("no launcher activity in " + pkg);

        migrateData(pkg);
        int s = registry.slotOf(pkg, SLOTS);
        String owner = registry.slotOwner(s);
        if (owner != null && !owner.equals(pkg)) killSlotProcess(s);
        registry.setSlotOwner(s, pkg);

        Intent target = new Intent(Intent.ACTION_MAIN)
                .addCategory(Intent.CATEGORY_LAUNCHER)
                .setClassName(pkg, launcher);
        Intent go = ProxyActivity.wrap(host.getPackageName(), s, pkg, target).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        android.os.Bundle opts = flag("floating") ? floatingOptions() : null;
        if (flag("assistive")) {
            try {
                if (android.provider.Settings.canDrawOverlays(host)) {
                    Intent svc = new Intent().setClassName(host, "nafa.nekolabs.nekocore.ui.AssistiveService");
                    if (android.os.Build.VERSION.SDK_INT >= 26) host.startForegroundService(svc); else host.startService(svc);
                }
            } catch (Throwable t) { Diag.log("BoxCore", "assistive start failed: " + t, null); }
        }
        host.startActivity(go, opts);
    }

    /** Ask for a freeform (floating) window. Only honoured when the phone has freeform windows enabled. */
    private android.os.Bundle floatingOptions() {
        try {
            android.util.DisplayMetrics dm = host.getResources().getDisplayMetrics();
            int w = dm.widthPixels * 82 / 100, h = dm.heightPixels * 62 / 100;
            int l = (dm.widthPixels - w) / 2, t = dm.heightPixels * 12 / 100;
            android.app.ActivityOptions o = android.app.ActivityOptions.makeBasic();
            o.setLaunchBounds(new android.graphics.Rect(l, t, l + w, t + h));
            try { o.getClass().getMethod("setLaunchWindowingMode", int.class).invoke(o, 5); } catch (Throwable ignored) {}
            return o.toBundle();
        } catch (Throwable t) { return null; }
    }

    public void stop(String pkg) {
        int s = registry.slotOf(pkg, SLOTS);
        if (pkg.equals(registry.slotOwner(s))) killSlotProcess(s);
    }

    private void killSlotProcess(int s) {
        ActivityManager am = (ActivityManager) host.getSystemService(Context.ACTIVITY_SERVICE);
        List<ActivityManager.RunningAppProcessInfo> ps = am.getRunningAppProcesses();
        if (ps == null) return;
        for (ActivityManager.RunningAppProcessInfo p : ps) {
            if ((hostPackage() + ":p" + s).equals(p.processName)) {
                Process.killProcess(p.pid); // same uid, allowed
                try { Thread.sleep(300); } catch (InterruptedException ignored) {}
            }
        }
    }
}
