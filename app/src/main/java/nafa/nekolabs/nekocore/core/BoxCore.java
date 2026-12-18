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
    public File sharedStorage() {
        File d = new File(root, "storage/emulated/" + USER);
        if (!d.isDirectory()) {
            d.mkdirs();
            for (String n : new String[]{"DCIM", "Download", "Pictures", "Movies", "Music", "Documents", "Podcasts", "Ringtones", "Alarms", "Notifications"})
                new File(d, n).mkdirs();
        }
        return d;
    }

    public File virtualRoot(String pkg) { return new File(root, "virtual/" + USER + "/" + pkg); }

    public void launch(String pkg) throws Exception {
        GuestApp app = registry.get(pkg);
        if (app == null) throw new IllegalArgumentException("not installed in sandbox: " + pkg);
        String launcher = GuestInstaller.findLauncher(app.apk(), pkg);
        if (launcher == null) throw new IllegalStateException("no launcher activity in " + pkg);

        int s = registry.slotOf(pkg, SLOTS);
        String owner = registry.slotOwner(s);
        if (owner != null && !owner.equals(pkg)) killSlotProcess(s);
        registry.setSlotOwner(s, pkg);

        Intent target = new Intent(Intent.ACTION_MAIN)
                .addCategory(Intent.CATEGORY_LAUNCHER)
                .setClassName(pkg, launcher);
        host.startActivity(ProxyActivity.wrap(host.getPackageName(), s, pkg, target).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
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
