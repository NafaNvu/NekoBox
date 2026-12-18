package nafa.nekolabs.nekocore.hook;

import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import nafa.nekolabs.nekocore.core.Diag;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;

/** Intents that would leave the sandbox (APK installs, photo/file pickers) are redirected to NekoCore's own screens. */
final class IntentRewrites {
    private static final String TAG = "NEKO.Rewrite";
    private IntentRewrites() {}

    /**
     * Apps sometimes name their own components with a package other than the one they are installed under
     * (microG hard-codes com.google.android.gms). If the class is declared by the guest, point it at the guest.
     */
    static Intent toGuest(Intent it, Context host, nafa.nekolabs.nekocore.core.GuestApp app) {
        android.content.ComponentName c = it.getComponent();
        if (c == null || app == null || app.pkg.equals(c.getPackageName()) || host.getPackageName().equals(c.getPackageName())) return null;
        android.content.pm.PackageInfo pi = nafa.nekolabs.nekocore.core.GuestInstaller.packageInfo(host, app, 0);
        if (pi == null || pi.activities == null) return null;
        for (android.content.pm.ActivityInfo ai : pi.activities) {
            if (ai.name.equals(c.getClassName())) {
                Intent n = new Intent(it);
                n.setComponent(new android.content.ComponentName(app.pkg, ai.name));
                return n;
            }
        }
        return null;
    }

    static Intent rewrite(Intent it, Context host) {
        String act = it.getAction();
        if (act == null || it.getComponent() != null) return null;
        Uri data = it.getData();
        String type = it.getType();
        boolean install = act.equals("android.intent.action.INSTALL_PACKAGE")
                || (act.equals(Intent.ACTION_VIEW) && ("application/vnd.android.package-archive".equals(type)
                    || (data != null && data.getPath() != null && data.getPath().toLowerCase().endsWith(".apk"))));
        if (install && data != null && !"package".equals(data.getScheme())) {
            try {
                File f = new File(host.getCacheDir(), "import-" + System.nanoTime() + ".apk");
                try (InputStream in = host.getContentResolver().openInputStream(data); FileOutputStream out = new FileOutputStream(f)) {
                    if (in == null) return null;
                    byte[] buf = new byte[65536];
                    for (int r; (r = in.read(buf)) > 0; ) out.write(buf, 0, r);
                }
                return new Intent().setClassName(host, "nafa.nekolabs.nekocore.ui.AddAppActivity").putExtra("apk_path", f.getPath());
            } catch (Throwable t) { Diag.log(TAG, "apk copy failed: " + t, null); return null; }
        }
        if (act.equals(Intent.ACTION_OPEN_DOCUMENT_TREE) || act.equals(Intent.ACTION_CREATE_DOCUMENT)) {
            return new Intent().setClassName(host, "nafa.nekolabs.nekocore.ui.SafActivity")
                    .putExtra("action", act)
                    .putExtra("type", type == null ? "*/*" : type)
                    .putExtra("name", it.getStringExtra(Intent.EXTRA_TITLE));
        }
        boolean picker = act.equals(Intent.ACTION_GET_CONTENT) || act.equals(Intent.ACTION_OPEN_DOCUMENT) || act.equals(Intent.ACTION_PICK);
        if (picker) {
            String[] mimes = it.getStringArrayExtra(Intent.EXTRA_MIME_TYPES);
            boolean media = type != null && (type.startsWith("image/") || type.startsWith("video/") || type.startsWith("audio/") || type.equals("*/*"));
            boolean anyOf = mimes != null && mimes.length > 0;
            boolean mediaData = data != null && "media".equals(data.getAuthority());
            if (media || anyOf || mediaData) {
                return new Intent().setClassName(host, "nafa.nekolabs.nekocore.ui.PickerActivity")
                        .putExtra("type", type == null ? "*/*" : type)
                        .putExtra("mimes", mimes)
                        .putExtra("multiple", it.getBooleanExtra(Intent.EXTRA_ALLOW_MULTIPLE, false));
            }
        }
        return null;
    }
}
