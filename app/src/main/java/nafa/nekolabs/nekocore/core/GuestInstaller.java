package nafa.nekolabs.nekocore.core;

import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.res.AssetManager;
import android.content.res.XmlResourceParser;
import android.os.Build;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.Enumeration;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/** Copies a guest APK into the sandbox and builds the PackageInfo the framework hooks need. */
public final class GuestInstaller {
    private static final String ANDROID_NS = "http://schemas.android.com/apk/res/android";
    private GuestInstaller() {}

    public static GuestApp installFromInstalled(Context c, String pkg) throws Exception {
        ApplicationInfo ai = c.getPackageManager().getApplicationInfo(pkg, 0);
        return installApk(c, new File(ai.sourceDir), ai.splitSourceDirs, ai.splitNames);
    }

    public static GuestApp installFromFile(Context c, File apk) throws Exception { return installApk(c, apk, null, null); }

    public static GuestApp installApk(Context c, File src, String[] splitSrc, String[] splitNames) throws Exception {
        BoxCore core = BoxCore.get();
        PackageManager pm = c.getPackageManager();
        PackageInfo pi = pm.getPackageArchiveInfo(src.getPath(), PackageManager.GET_ACTIVITIES | PackageManager.GET_META_DATA);
        if (pi == null) throw new IOException("Not a valid APK: " + src);
        String pkg = pi.packageName;
        if (pkg.equals(c.getPackageName())) throw new IOException("Cannot clone the host app into itself");

        File dir = core.appDir(pkg);
        File apk = new File(dir, "base.apk");
        File lib = new File(dir, "lib");
        deleteRec(dir);
        if (!lib.mkdirs() && !lib.isDirectory()) throw new IOException("mkdir " + lib);
        copy(new FileInputStream(src), new FileOutputStream(apk));
        apk.setReadOnly(); // Android 14 refuses to load writable dex files.
        java.util.List<File> all = new java.util.ArrayList<>();
        all.add(apk);
        org.json.JSONArray splitPaths = new org.json.JSONArray(), names = new org.json.JSONArray();
        if (splitSrc != null) {
            for (int i = 0; i < splitSrc.length; i++) {
                File sp = new File(dir, "split_" + i + ".apk");
                copy(new FileInputStream(splitSrc[i]), new FileOutputStream(sp));
                sp.setReadOnly();
                all.add(sp);
                splitPaths.put(sp.getPath());
                names.put(splitNames != null && i < splitNames.length ? splitNames[i] : "split_" + i);
            }
        }
        extractLibs(all, lib);
        diagDex(pkg, all);

        pi.applicationInfo.sourceDir = pi.applicationInfo.publicSourceDir = apk.getPath();
        String label = String.valueOf(pi.applicationInfo.loadLabel(pm));
        core.registry().put(pkg, label, apk.getPath(), lib.getPath());
        core.registry().update(pkg, "splits", splitPaths);
        core.registry().update(pkg, "splitNames", names);
        Diag.i("NEKO.Install", pkg + ": base + " + splitPaths.length() + " split(s)");
        core.virtualRoot(pkg).mkdirs();
        return core.registry().get(pkg);
    }

    /** Logs where an app keeps its code, so "class not found" crashes in split/bundle apps can be traced. */
    private static void diagDex(String pkg, java.util.List<File> apks) {
        for (File f : apks) {
            try (java.util.zip.ZipFile z = new java.util.zip.ZipFile(f)) {
                int dex = 0;
                StringBuilder odd = new StringBuilder();
                for (java.util.Enumeration<? extends java.util.zip.ZipEntry> e = z.entries(); e.hasMoreElements(); ) {
                    String n = e.nextElement().getName();
                    if (n.matches("classes\\d*\\.dex")) dex++;
                    else if ((n.endsWith(".dex") || n.endsWith(".odex") || n.contains("dex")) && odd.length() < 400) odd.append(n).append(' ');
                }
                Diag.i("NEKO.Install", pkg + " " + f.getName() + ": classes.dex x" + dex + (odd.length() > 0 ? " other: " + odd : ""));
            } catch (Throwable t) { Diag.i("NEKO.Install", pkg + " " + f.getName() + ": zip read failed " + t); }
        }
    }

    public static void uninstall(String pkg) {
        BoxCore core = BoxCore.get();
        core.registry().remove(pkg);
        deleteRec(core.appDir(pkg));
        deleteRec(core.virtualRoot(pkg)); // wipes the guest's private data and virtual sdcard
    }

    /** Native libs may live in the base APK or in a config split (config.arm64_v8a). */
    private static void extractLibs(java.util.List<File> apks, File outDir) throws IOException {
        for (String abi : Build.SUPPORTED_64_BIT_ABIS) {
            boolean any = false;
            for (File apk : apks) {
                try (ZipFile z = new ZipFile(apk)) {
                    for (Enumeration<? extends ZipEntry> e = z.entries(); e.hasMoreElements(); ) {
                        ZipEntry ze = e.nextElement();
                        String n = ze.getName();
                        if (!n.startsWith("lib/" + abi + "/") || !n.endsWith(".so")) continue;
                        any = true;
                        copy(z.getInputStream(ze), new FileOutputStream(new File(outDir, n.substring(n.lastIndexOf('/') + 1))));
                    }
                }
            }
            if (any) return; // first ABI that has libs wins
        }
    }

    /** ApplicationInfo/ActivityInfo of the guest, with paths rewritten to the sandbox. */
    public static PackageInfo packageInfo(Context c, GuestApp app, int flags) {
        PackageInfo pi = c.getPackageManager().getPackageArchiveInfo(app.apk(), flags | PackageManager.GET_ACTIVITIES | PackageManager.GET_PROVIDERS | PackageManager.GET_SERVICES | PackageManager.GET_RECEIVERS);
        if (pi == null) return null;
        fix(pi.applicationInfo, app);
        if (pi.activities != null) for (android.content.pm.ActivityInfo a : pi.activities) fix(a.applicationInfo, app);
        if (pi.providers != null) for (android.content.pm.ProviderInfo p : pi.providers) fix(p.applicationInfo, app);
        if (pi.services != null) for (android.content.pm.ServiceInfo sv : pi.services) fix(sv.applicationInfo, app);
        if (pi.receivers != null) for (android.content.pm.ActivityInfo r : pi.receivers) fix(r.applicationInfo, app);
        return pi;
    }

    private static final java.util.Map<String, Boolean> HTTP_LEGACY = new java.util.concurrent.ConcurrentHashMap<>();

    /** True when the app's manifest declares uses-library org.apache.http.legacy (found by scanning the binary manifest). */
    static boolean usesHttpLegacy(GuestApp app) {
        Boolean known = HTTP_LEGACY.get(app.apk());
        if (known != null) return known;
        boolean found = false;
        try (java.util.zip.ZipFile z = new java.util.zip.ZipFile(app.apk())) {
            java.util.zip.ZipEntry e = z.getEntry("AndroidManifest.xml");
            if (e != null) {
                java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream();
                try (java.io.InputStream in = z.getInputStream(e)) {
                    byte[] buf = new byte[8192];
                    for (int n; (n = in.read(buf)) > 0; ) bo.write(buf, 0, n);
                }
                byte[] b = bo.toByteArray();
                found = indexOf(b, "org.apache.http.legacy".getBytes(java.nio.charset.StandardCharsets.UTF_16LE)) >= 0
                        || indexOf(b, "org.apache.http.legacy".getBytes(java.nio.charset.StandardCharsets.UTF_8)) >= 0;
            }
        } catch (Throwable ignored) {}
        HTTP_LEGACY.put(app.apk(), found);
        Diag.log("NEKO.Install", app.pkg + ": uses-library org.apache.http.legacy = " + found, null);
        return found;
    }

    private static int indexOf(byte[] h, byte[] n) {
        outer:
        for (int i = 0; i + n.length <= h.length; i++) {
            for (int j = 0; j < n.length; j++) if (h[i + j] != n[j]) continue outer;
            return i;
        }
        return -1;
    }

    static void fix(ApplicationInfo ai, GuestApp app) {
        BoxCore core = BoxCore.get();
        ai.sourceDir = ai.publicSourceDir = app.apk();
        String[] sp = app.splits();
        if (sp != null) {
            ai.splitSourceDirs = sp;
            ai.splitPublicSourceDirs = sp;
            ai.splitNames = app.splitNames();
        }
        if (usesHttpLegacy(app)) {
            // The app asked for the optional Apache HTTP library (it also carries commons-codec). The system
            // adds it to the class loader for installed apps; archive parsing does not.
            File legacy = new File("/system/framework/org.apache.http.legacy.jar");
            if (legacy.isFile()) { try { Reflect.set(ai, "sharedLibraryFiles", new String[]{legacy.getPath()}); } catch (Throwable ignored) {} }
        }
        ai.nativeLibraryDir = app.libDir();
        ai.dataDir = new File(core.virtualRoot(app.pkg), "data").getPath();
        try { Reflect.set(ai, "credentialProtectedDataDir", ai.dataDir); } catch (Throwable ignored) {} // hidden field
        ai.deviceProtectedDataDir = new File(core.virtualRoot(app.pkg), "data_de").getPath();
        ai.uid = android.os.Process.myUid();
        ai.processName = core.hostPackage() + ":p" + core.currentSlot();
        ai.flags &= ~ApplicationInfo.FLAG_EXTERNAL_STORAGE;
    }

    /** Fully-qualified class name of the MAIN/LAUNCHER activity, or null. */
    public static String findLauncher(String apk, String pkg) throws Exception {
        AssetManager am = AssetManager.class.getDeclaredConstructor().newInstance();
        int cookie = (Integer) AssetManager.class.getMethod("addAssetPath", String.class).invoke(am, apk);
        try (XmlResourceParser p = am.openXmlResourceParser(cookie, "AndroidManifest.xml")) {
            String cur = null, alias = null;
            boolean main = false, launcher = false;
            for (int ev = p.getEventType(); ev != XmlResourceParser.END_DOCUMENT; ev = p.next()) {
                if (ev == XmlResourceParser.START_TAG) {
                    String t = p.getName();
                    if (t.equals("activity") || t.equals("activity-alias")) {
                        cur = p.getAttributeValue(ANDROID_NS, t.equals("activity") ? "name" : "targetActivity");
                        main = launcher = false;
                    } else if (cur != null && t.equals("action")) {
                        main |= "android.intent.action.MAIN".equals(p.getAttributeValue(ANDROID_NS, "name"));
                    } else if (cur != null && t.equals("category")) {
                        launcher |= "android.intent.category.LAUNCHER".equals(p.getAttributeValue(ANDROID_NS, "name"));
                    }
                } else if (ev == XmlResourceParser.END_TAG) {
                    String t = p.getName();
                    if ((t.equals("activity") || t.equals("activity-alias")) && cur != null) {
                        if (main && launcher) return qualify(pkg, cur);
                        cur = null;
                    }
                }
            }
        }
        return null;
    }

    /** action -> service class, from the manifest's service intent-filters (for implicit service intents). */
    public static java.util.Map<String, String> serviceActions(String apk, String pkg) throws Exception {
        java.util.Map<String, String> out = new java.util.HashMap<>();
        AssetManager am = AssetManager.class.getDeclaredConstructor().newInstance();
        int cookie = (Integer) AssetManager.class.getMethod("addAssetPath", String.class).invoke(am, apk);
        try (XmlResourceParser p = am.openXmlResourceParser(cookie, "AndroidManifest.xml")) {
            String svc = null;
            for (int ev = p.getEventType(); ev != XmlResourceParser.END_DOCUMENT; ev = p.next()) {
                if (ev == XmlResourceParser.START_TAG) {
                    if (p.getName().equals("service")) svc = qualify(pkg, p.getAttributeValue(ANDROID_NS, "name"));
                    else if (svc != null && p.getName().equals("action")) {
                        String a = p.getAttributeValue(ANDROID_NS, "name");
                        if (a != null) out.put(a, svc);
                    }
                } else if (ev == XmlResourceParser.END_TAG && p.getName().equals("service")) svc = null;
            }
        }
        return out;
    }

    /** action -> component classes, from the manifest's <tag> intent-filters (tag: "service" or "receiver"). */
    public static java.util.Map<String, java.util.List<String>> componentActions(String apk, String pkg, String tag) throws Exception {
        java.util.Map<String, java.util.List<String>> out = new java.util.HashMap<>();
        AssetManager am = AssetManager.class.getDeclaredConstructor().newInstance();
        int cookie = (Integer) AssetManager.class.getMethod("addAssetPath", String.class).invoke(am, apk);
        try (XmlResourceParser p = am.openXmlResourceParser(cookie, "AndroidManifest.xml")) {
            String cur = null;
            for (int ev = p.getEventType(); ev != XmlResourceParser.END_DOCUMENT; ev = p.next()) {
                if (ev == XmlResourceParser.START_TAG) {
                    if (p.getName().equals(tag)) cur = qualify(pkg, p.getAttributeValue(ANDROID_NS, "name"));
                    else if (cur != null && p.getName().equals("action")) {
                        String a = p.getAttributeValue(ANDROID_NS, "name");
                        if (a != null) out.computeIfAbsent(a, k -> new java.util.ArrayList<>()).add(cur);
                    }
                } else if (ev == XmlResourceParser.END_TAG && p.getName().equals(tag)) cur = null;
            }
        }
        return out;
    }

    private static String qualify(String pkg, String n) {
        if (n == null) return null;
        if (n.startsWith(".")) return pkg + n;
        return n.contains(".") ? n : pkg + "." + n;
    }

    static void copy(InputStream in, OutputStream out) throws IOException {
        try (InputStream i = in; OutputStream o = out) {
            byte[] b = new byte[64 * 1024];
            for (int n; (n = i.read(b)) > 0; ) o.write(b, 0, n);
        }
    }

    static void deleteRec(File f) {
        File[] kids = f.listFiles();
        if (kids != null) for (File k : kids) deleteRec(k);
        f.delete();
    }
}
