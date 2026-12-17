package dev.nekobox.hook;

import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import dev.nekobox.core.Diag;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;

/** Intents that would leave the sandbox (APK installs, photo/file pickers) are redirected to NekoBox's own screens. */
final class IntentRewrites {
    private static final String TAG = "NEKO.Rewrite";
    private IntentRewrites() {}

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
                return new Intent().setClassName(host, "dev.nekobox.ui.AddAppActivity").putExtra("apk_path", f.getPath());
            } catch (Throwable t) { Diag.log(TAG, "apk copy failed: " + t, null); return null; }
        }
        boolean picker = act.equals(Intent.ACTION_GET_CONTENT) || act.equals(Intent.ACTION_OPEN_DOCUMENT) || act.equals(Intent.ACTION_PICK);
        if (picker) {
            String[] mimes = it.getStringArrayExtra(Intent.EXTRA_MIME_TYPES);
            boolean media = type != null && (type.startsWith("image/") || type.startsWith("video/") || type.startsWith("audio/") || type.equals("*/*"));
            boolean anyOf = mimes != null && mimes.length > 0;
            boolean mediaData = data != null && "media".equals(data.getAuthority());
            if (media || anyOf || mediaData) {
                return new Intent().setClassName(host, "dev.nekobox.ui.PickerActivity")
                        .putExtra("type", type == null ? "*/*" : type)
                        .putExtra("mimes", mimes)
                        .putExtra("multiple", it.getBooleanExtra(Intent.EXTRA_ALLOW_MULTIPLE, false));
            }
        }
        return null;
    }
}
