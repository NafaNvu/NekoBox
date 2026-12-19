package nafa.nekolabs.nekocore.hook;

import android.app.Activity;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.Handler;
import android.os.Looper;
import android.os.Process;
import android.view.KeyEvent;
import android.view.View;
import nafa.nekolabs.nekocore.core.BoxCore;
import nafa.nekolabs.nekocore.core.Diag;
import java.lang.ref.WeakReference;

/**
 * Runs inside a guest process. Receives commands from the Assistive Touch overlay (back / close) and
 * hides the phone's navigation bar while the guest is in front.
 */
public final class GuestControl {
    public static final String ACTION = "nafa.nekolabs.nekocore.GUEST_CMD";
    private static final String TAG = "GuestControl";
    private static final Handler UI = new Handler(Looper.getMainLooper());
    private static volatile WeakReference<Activity> current = new WeakReference<>(null);
    private static boolean installed;

    private GuestControl() {}

    public static synchronized void install() {
        if (installed) return;
        try {
            Context host = BoxCore.get().context();
            host.registerReceiver(new BroadcastReceiver() {
                @Override public void onReceive(Context c, Intent i) { handle(i.getStringExtra("cmd")); }
            }, new IntentFilter(ACTION));
            installed = true;
        } catch (Throwable t) { Diag.log(TAG, "receiver failed: " + t, null); }
    }

    public static void onResume(Activity a) {
        current = new WeakReference<>(a);
        if (!hideNav()) return;
        apply(a);
        UI.postDelayed(() -> apply(a), 600);
        try {
            a.getWindow().getDecorView().setOnSystemUiVisibilityChangeListener(v -> {
                if (hideNav()) UI.postDelayed(() -> apply(a), 1500);
            });
        } catch (Throwable ignored) {}
    }

    private static boolean hideNav() {
        try { return BoxCore.get().flag("assistive") && BoxCore.get().flag("hidenav"); }
        catch (Throwable t) { return false; }
    }

    private static void apply(Activity a) {
        try {
            View d = a.getWindow().getDecorView();
            d.setSystemUiVisibility(d.getSystemUiVisibility()
                    | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                    | View.SYSTEM_UI_FLAG_LAYOUT_STABLE | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION);
        } catch (Throwable ignored) {}
    }

    private static void handle(String cmd) {
        UI.post(() -> {
            Activity a = current.get();
            if ("back".equals(cmd)) {
                if (a == null) return;
                a.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BACK));
                a.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_BACK));
            } else if ("close".equals(cmd)) {
                if (a != null) { try { a.finishAndRemoveTask(); } catch (Throwable ignored) {} }
                UI.postDelayed(() -> Process.killProcess(Process.myPid()), 350);
            }
        });
    }
}
