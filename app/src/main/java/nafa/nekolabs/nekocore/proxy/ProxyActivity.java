package nafa.nekolabs.nekocore.proxy;

import android.app.Activity;
import android.content.ComponentName;
import android.content.Intent;
import android.os.Bundle;
import android.widget.Toast;

/**
 * Manifest-declared stand-ins. The framework hooks swap the ActivityInfo/Intent back to the
 * guest's real activity before ActivityThread instantiates anything, so this class's body
 * only runs when that swap failed.
 */
public class ProxyActivity extends Activity {
    public static final String EXTRA_TARGET = "bbrs.target";
    public static final String EXTRA_PKG = "bbrs.pkg";

    public static Intent wrap(String hostPkg, int slot, String guestPkg, Intent target) {
        Intent i = new Intent();
        i.setComponent(new ComponentName(hostPkg, ProxyActivity.class.getName() + "$P" + slot));
        i.putExtra(EXTRA_TARGET, target);
        i.putExtra(EXTRA_PKG, guestPkg);
        i.setFlags(target.getFlags());
        return i;
    }

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        Toast.makeText(this, "Sandbox failed to start the app (see logcat: NEKO)", Toast.LENGTH_LONG).show();
        finish();
    }

    public static class P0 extends ProxyActivity {}
    public static class P1 extends ProxyActivity {}
    public static class P2 extends ProxyActivity {}
    public static class P3 extends ProxyActivity {}
    public static class P4 extends ProxyActivity {}
}
