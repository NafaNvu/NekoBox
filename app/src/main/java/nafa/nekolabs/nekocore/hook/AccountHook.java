package nafa.nekolabs.nekocore.hook;

import android.accounts.Account;
import android.content.Intent;
import android.os.Bundle;
import nafa.nekolabs.nekocore.core.BoxCore;
import nafa.nekolabs.nekocore.core.Diag;
import java.io.File;
import java.io.FileOutputStream;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * NekoCore's own account database.
 *
 * Android only lets the app that owns an account type's authenticator add or change accounts of
 * that type. A guest such as microG is not registered with the system, so adding a
 * "com.google" account fails with "uid cannot explicitly add accounts of type". Instead, the
 * guests see an AccountManager backed by one JSON file shared by all NekoCore processes.
 * Everything the system would have kept for the account (password, user data, auth tokens) is
 * stored there, so guests read back exactly what they wrote.
 *
 * Calls that need a real authenticator service (addAccount, confirmCredentials, ...) are left
 * to the system.
 */
final class AccountHook extends Spoof.H {
    private static final String TAG = "NEKO.Accounts";
    private static final Object LOCK = new Object();
    private final String guest, host;

    AccountHook(Object real, String guest, String host) { super(real); this.guest = guest; this.host = host; }

    // ---- storage ---------------------------------------------------------------------------------
    private static File file() { return new File(BoxCore.get().context().getFilesDir(), "accounts.json"); }

    private static JSONArray load() {
        try {
            File f = file();
            if (!f.exists()) return new JSONArray();
            byte[] b = java.nio.file.Files.readAllBytes(f.toPath());
            return new JSONArray(new String(b, StandardCharsets.UTF_8));
        } catch (Throwable t) { Diag.log(TAG, "load: " + t, null); return new JSONArray(); }
    }

    private static void save(JSONArray a) {
        try {
            File f = file(), tmp = new File(f.getPath() + ".tmp");
            try (FileOutputStream o = new FileOutputStream(tmp)) { o.write(a.toString().getBytes(StandardCharsets.UTF_8)); o.getFD().sync(); }
            if (!tmp.renameTo(f)) throw new java.io.IOException("rename failed");
        } catch (Throwable t) { Diag.log(TAG, "save: " + t, null); }
    }

    private static int find(JSONArray a, Account acc) {
        if (acc == null) return -1;
        for (int i = 0; i < a.length(); i++) {
            JSONObject o = a.optJSONObject(i);
            if (o != null && acc.name.equals(o.optString("name")) && acc.type.equals(o.optString("type"))) return i;
        }
        return -1;
    }

    private static JSONObject map(JSONObject o, String key) {
        JSONObject m = o.optJSONObject(key);
        if (m == null) { m = new JSONObject(); try { o.put(key, m); } catch (Throwable ignored) {} }
        return m;
    }

    private static Account[] accounts(String type) {
        List<Account> out = new ArrayList<>();
        JSONArray a = load();
        for (int i = 0; i < a.length(); i++) {
            JSONObject o = a.optJSONObject(i);
            if (o == null) continue;
            if (type == null || type.equals(o.optString("type"))) out.add(new Account(o.optString("name"), o.optString("type")));
        }
        return out.toArray(new Account[0]);
    }

    private static void changed() {
        try { GuestBroadcasts.deliver(new Intent("android.accounts.LOGIN_ACCOUNTS_CHANGED")); } catch (Throwable ignored) {}
    }

    // ---- helpers over the (version dependent) argument lists -------------------------------------
    private static Account acc(Object[] a) {
        if (a != null) for (Object o : a) if (o instanceof Account) return (Account) o;
        return null;
    }

    private static String str(Object[] a, int n) {
        int k = 0;
        if (a != null) for (Object o : a) if (o instanceof String) { if (k++ == n) return (String) o; }
        return null;
    }

    private static Bundle bundle(Object[] a) {
        if (a != null) for (Object o : a) if (o instanceof Bundle) return (Bundle) o;
        return null;
    }

    private static void respond(Object response, Bundle ok, int errCode, String err) {
        if (response == null) return;
        try {
            if (ok != null) response.getClass().getMethod("onResult", Bundle.class).invoke(response, ok);
            else response.getClass().getMethod("onError", int.class, String.class).invoke(response, errCode, err);
        } catch (Throwable t) { Diag.log(TAG, "respond: " + t, null); }
    }

    private static Bundle bool(boolean v) { Bundle b = new Bundle(); b.putBoolean("booleanResult", v); return b; }

    private static Object zero(Class<?> r) {
        if (r == boolean.class) return false;
        if (r == int.class) return 0;
        if (r == long.class) return 0L;
        return null;
    }

    // ---- the service -----------------------------------------------------------------------------
    @Override public Object invoke(Object proxy, Method m, Object[] args) throws Throwable {
        String n = m.getName();
        try {
            Object[] a = args == null ? new Object[0] : args;
            synchronized (LOCK) {
                switch (n) {
                    case "addAccountExplicitly":
                    case "addAccountExplicitlyWithVisibility": {
                        Account acc = acc(a);
                        if (acc == null) break;
                        JSONArray all = load();
                        if (find(all, acc) >= 0) return false;
                        JSONObject o = new JSONObject();
                        o.put("name", acc.name); o.put("type", acc.type);
                        o.put("password", str(a, 0) == null ? JSONObject.NULL : str(a, 0));
                        JSONObject ud = map(o, "userdata");
                        Bundle b = bundle(a);
                        if (b != null) for (String k : b.keySet()) { Object v = b.get(k); if (v != null) ud.put(k, String.valueOf(v)); }
                        all.put(o);
                        save(all);
                        Diag.log(TAG, "added account type=" + acc.type + " (stored in NekoCore)", null);
                        changed();
                        return true;
                    }
                    case "removeAccountExplicitly": {
                        Account acc = acc(a);
                        boolean ok = remove(acc);
                        if (ok) changed();
                        return ok;
                    }
                    case "removeAccount":
                    case "removeAccountAsUser": {
                        Account acc = acc(a);
                        boolean ok = remove(acc);
                        respond(a.length > 0 ? a[0] : null, bool(ok), 0, null);
                        if (ok) changed();
                        return zero(m.getReturnType());
                    }
                    case "getAccounts":
                    case "getAccountsAsUser":
                    case "getAccountsByTypeForPackage":
                    case "getAccountsForPackage":
                    case "getSharedAccountsAsUser": {
                        String type = null;
                        if (n.equals("getAccounts") || n.equals("getAccountsAsUser") || n.equals("getAccountsByTypeForPackage")) type = str(a, 0);
                        return accounts(type);
                    }
                    case "getAccountsByFeatures": {
                        String type = str(a, 0);
                        Bundle b = new Bundle();
                        b.putParcelableArray("accounts", accounts(type));
                        respond(a.length > 0 ? a[0] : null, b, 0, null);
                        return zero(m.getReturnType());
                    }
                    case "hasFeatures": {
                        respond(a.length > 0 ? a[0] : null, bool(find(load(), acc(a)) >= 0), 0, null);
                        return zero(m.getReturnType());
                    }
                    case "getPassword": {
                        JSONArray all = load(); int i = find(all, acc(a));
                        if (i < 0) break;
                        String p = all.getJSONObject(i).optString("password", null);
                        return "null".equals(p) ? null : p;
                    }
                    case "setPassword":
                    case "clearPassword": {
                        JSONArray all = load(); int i = find(all, acc(a));
                        if (i < 0) break;
                        all.getJSONObject(i).put("password", n.equals("clearPassword") || str(a, 0) == null ? JSONObject.NULL : str(a, 0));
                        save(all);
                        return null;
                    }
                    case "getUserData": {
                        JSONArray all = load(); int i = find(all, acc(a));
                        if (i < 0) break;
                        return all.getJSONObject(i).optJSONObject("userdata") == null ? null
                                : all.getJSONObject(i).getJSONObject("userdata").optString(str(a, 0), null);
                    }
                    case "setUserData": {
                        JSONArray all = load(); int i = find(all, acc(a));
                        if (i < 0) break;
                        JSONObject ud = map(all.getJSONObject(i), "userdata");
                        if (str(a, 1) == null) ud.remove(str(a, 0)); else ud.put(str(a, 0), str(a, 1));
                        save(all);
                        return null;
                    }
                    case "peekAuthToken": {
                        JSONArray all = load(); int i = find(all, acc(a));
                        if (i < 0) break;
                        String v = map(all.getJSONObject(i), "tokens").optString(str(a, 0), null);
                        return v;
                    }
                    case "setAuthToken": {
                        JSONArray all = load(); int i = find(all, acc(a));
                        if (i < 0) break;
                        JSONObject t = map(all.getJSONObject(i), "tokens");
                        if (str(a, 1) == null) t.remove(str(a, 0)); else t.put(str(a, 0), str(a, 1));
                        save(all);
                        return null;
                    }
                    case "invalidateAuthToken": {
                        String type = str(a, 0), tok = str(a, 1);
                        JSONArray all = load();
                        boolean any = false;
                        for (int i = 0; i < all.length(); i++) {
                            JSONObject o = all.getJSONObject(i);
                            if (!type.equals(o.optString("type"))) continue;
                            JSONObject t = map(o, "tokens");
                            for (Iterator<String> it = t.keys(); it.hasNext(); ) {
                                String k = it.next();
                                if (tok != null && tok.equals(t.optString(k))) { it.remove(); any = true; }
                            }
                        }
                        if (any) save(all);
                        return null;
                    }
                    case "getAuthToken": {
                        Account acc = acc(a);
                        JSONArray all = load(); int i = find(all, acc);
                        if (i < 0) break;
                        String v = map(all.getJSONObject(i), "tokens").optString(str(a, 0), null);
                        if (v == null) {
                            Diag.log(TAG, "getAuthToken " + str(a, 0) + " for " + acc.type + ": none stored", null);
                            respond(a[0], null, 6 /* ERROR_CODE_UNSUPPORTED_OPERATION */, "no token stored in NekoCore");
                        } else {
                            Bundle b = new Bundle();
                            b.putString("authAccount", acc.name); b.putString("accountType", acc.type); b.putString("authtoken", v);
                            respond(a[0], b, 0, null);
                        }
                        return zero(m.getReturnType());
                    }
                    case "renameAccount": {
                        Account acc = acc(a);
                        JSONArray all = load(); int i = find(all, acc);
                        if (i < 0) break;
                        all.getJSONObject(i).put("name", str(a, 0));
                        save(all);
                        Bundle b = new Bundle();
                        b.putString("authAccount", str(a, 0)); b.putString("accountType", acc.type);
                        respond(a[0], b, 0, null);
                        changed();
                        return zero(m.getReturnType());
                    }
                    case "getAccountVisibility": return 1; // VISIBILITY_VISIBLE
                    case "setAccountVisibility": return true;
                    case "getAccountsAndVisibilityForPackage": {
                        Map<Account, Integer> r = new HashMap<>();
                        String type = str(a, 1);
                        for (Account x : accounts(type)) r.put(x, 1);
                        return r;
                    }
                    case "getPackagesAndVisibilityForAccount": return new HashMap<String, Integer>();
                    case "registerAccountListener":
                    case "unregisterAccountListener": return null;
                    default: break;
                }
            }
        } catch (Throwable t) { Diag.log(TAG, n + ": " + t, t); }
        return Spoof.invokeReal(real, m, Spoof.pkgArgs(args, guest, host));
    }

    private static boolean remove(Account acc) throws Exception {
        JSONArray all = load();
        int i = find(all, acc);
        if (i < 0) return false;
        JSONArray out = new JSONArray();
        for (int k = 0; k < all.length(); k++) if (k != i) out.put(all.get(k));
        save(out);
        Diag.log(TAG, "removed account type=" + acc.type, null);
        return true;
    }
}
