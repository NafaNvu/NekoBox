package dev.nekobox.proxy;

import android.app.Application;
import android.content.Context;
import dev.nekobox.core.BoxCore;
import dev.nekobox.core.GuestRuntime;
import java.io.FileInputStream;

public class BoxApplication extends Application {
    @Override protected void attachBaseContext(Context base) {
        super.attachBaseContext(base);
        dev.nekobox.core.Reflect.exemptHiddenApis();
        BoxCore.attach(base);
        dev.nekobox.core.Diag.installCrashHandler();
        String proc = processName();
        int i = proc.lastIndexOf(":p");
        if (i > 0) {
            try { GuestRuntime.bootstrap(Integer.parseInt(proc.substring(i + 2))); }
            catch (NumberFormatException ignored) {}
        }
    }

    private String processName() {
        if (android.os.Build.VERSION.SDK_INT >= 28) return Application.getProcessName();
        try (FileInputStream in = new FileInputStream("/proc/self/cmdline")) {
            byte[] b = new byte[256];
            int n = in.read(b);
            int e = 0;
            while (e < n && b[e] != 0) e++;
            return new String(b, 0, e);
        } catch (Exception ex) { return ""; }
    }
}
