package nafa.nekolabs.nekocore.hook;

import android.content.ContentValues;
import android.content.Intent;
import android.content.res.AssetFileDescriptor;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.database.sqlite.SQLiteDatabase;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.widget.Toast;
import nafa.nekolabs.nekocore.core.BoxCore;
import nafa.nekolabs.nekocore.core.Diag;
import nafa.nekolabs.nekocore.core.MediaIndex;
import java.io.File;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.lang.reflect.Method;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * DownloadManager for guests. The system's download service writes with the system's own
 * permissions into the phone's real Download folder, so browsers that use DownloadManager would
 * bypass NekoCore's storage. content://downloads/... is answered here instead: the file is fetched
 * by a thread in the guest's own process and written into NekoCore's storage.
 */
final class DownloadVirtual {
    private static final String TAG = "NEKO.Downloads";
    private static final String[] COLS = {"uri", "hint", "_data", "title", "description", "mimetype", "destination", "visibility",
            "control", "status", "lastmod", "notificationpackage", "total_bytes", "current_bytes", "etag", "deleted", "is_public_api",
            "allow_write", "allowed_network_types", "allow_roaming", "is_visible_in_downloads_ui", "bypass_recommended_size_limit",
            "numfailed", "errorMsg", "headers", "cookiedata", "useragent", "referer", "otheruid", "entity", "mediaprovider_uri",
            "allow_metered", "flags", "scanned", "local_filename"};
    private static final Set<String> KNOWN = new HashSet<>();
    private static SQLiteDatabase db;
    private static final Set<Long> CANCELLED = new HashSet<>();
    private static final ExecutorService POOL = Executors.newCachedThreadPool();

    static { for (String c : COLS) KNOWN.add(c); }

    private DownloadVirtual() {}

    private static File root() { return BoxCore.get().sharedStorage(); }
    private static File store() { return new File(BoxCore.get().context().getFilesDir(), "downloads.json"); }

    static boolean wants(Object[] args) { return uriIndex(args) >= 0; }

    private static int uriIndex(Object[] args) {
        if (args != null) for (int i = 0; i < args.length; i++)
            if (args[i] instanceof Uri && "downloads".equals(((Uri) args[i]).getAuthority())) return i;
        return -1;
    }

    static Object handle(Method m, Object[] args) throws Throwable {
        int iu = uriIndex(args);
        if (iu < 0) return GuestServices.NOT_HANDLED;
        Uri uri = (Uri) args[iu];
        String n = m.getName();
        try {
            switch (n) {
                case "query": return query(uri, args, iu);
                case "insert": return insert(uri, args);
                case "delete": return delete(uri, args, iu);
                case "update": return update(uri, args);
                case "getType": return typeOf(uri);
                case "openFile": case "openAssetFile": case "openTypedAssetFile": return open(n, uri, args, iu);
                default: return GuestServices.NOT_HANDLED;
            }
        } catch (FileNotFoundException e) {
            throw e;
        } catch (Throwable t) {
            Diag.e(TAG, n + " failed", t);
            return n.equals("query") ? new MatrixCursor(new String[]{"_id"}) : GuestServices.NOT_HANDLED;
        }
    }

    // ---- table & persistence ---------------------------------------------------------------

    private static synchronized SQLiteDatabase db() {
        if (db != null) return db;
        db = SQLiteDatabase.create(null);
        StringBuilder sb = new StringBuilder("CREATE TABLE downloads(_id INTEGER PRIMARY KEY");
        for (String c : COLS) {
            sb.append(',').append(c).append(' ');
            switch (c) {
                case "uri": case "hint": case "_data": case "title": case "description": case "mimetype": case "notificationpackage":
                case "etag": case "errorMsg": case "headers": case "cookiedata": case "useragent": case "referer": case "entity":
                case "mediaprovider_uri": case "local_filename": sb.append("TEXT"); break;
                default: sb.append("INTEGER");
            }
        }
        db.execSQL(sb.append(')').toString());
        try {
            File f = store();
            if (f.exists()) {
                JSONArray a = new JSONArray(new String(java.nio.file.Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8));
                for (int i = 0; i < a.length(); i++) {
                    JSONObject o = a.getJSONObject(i);
                    ContentValues v = new ContentValues();
                    v.put("_id", o.getLong("_id"));
                    for (String c : COLS) if (o.has(c) && !o.isNull(c)) v.put(c, o.getString(c));
                    int st = v.getAsInteger("status") == null ? 190 : v.getAsInteger("status");
                    if (st < 200) { v.put("status", 491); v.put("errorMsg", "interrupted"); } // process died mid-download
                    db.insert("downloads", null, v);
                }
            }
        } catch (Throwable t) { Diag.log(TAG, "load: " + t, null); }
        return db;
    }

    private static synchronized void persist() {
        try {
            JSONArray a = new JSONArray();
            Cursor c = db().query("downloads", null, "deleted=0", null, null, null, "_id");
            try {
                while (c.moveToNext()) {
                    JSONObject o = new JSONObject();
                    for (int i = 0; i < c.getColumnCount(); i++) if (!c.isNull(i)) o.put(c.getColumnName(i), c.getString(i));
                    a.put(o);
                }
            } finally { c.close(); }
            File f = store(), tmp = new File(f.getPath() + ".tmp");
            try (FileOutputStream o = new FileOutputStream(tmp)) { o.write(a.toString().getBytes(StandardCharsets.UTF_8)); }
            tmp.renameTo(f);
        } catch (Throwable t) { Diag.log(TAG, "persist: " + t, null); }
    }

    private static long nextId() throws Exception {
        File f = new File(BoxCore.get().context().getFilesDir(), "downloads.seq");
        try (java.io.RandomAccessFile r = new java.io.RandomAccessFile(f, "rw"); FileChannel ch = r.getChannel(); FileLock lock = ch.lock()) {
            long id = r.length() >= 8 ? r.readLong() : 0;
            id++;
            r.seek(0); r.writeLong(id);
            return id;
        }
    }

    private static void set(long id, String col, Object val) {
        ContentValues v = new ContentValues();
        if (val instanceof Long) v.put(col, (Long) val); else if (val instanceof Integer) v.put(col, (Integer) val); else v.put(col, (String) val);
        synchronized (DownloadVirtual.class) { db().update("downloads", v, "_id=?", new String[]{String.valueOf(id)}); }
    }

    private static String where(Uri u, String sel) {
        List<String> w = new ArrayList<>();
        String last = u.getLastPathSegment();
        if (last != null && last.matches("\\d{1,18}")) w.add("_id=" + last);
        if (sel != null && !sel.isEmpty()) w.add("(" + sel + ")");
        return w.isEmpty() ? null : String.join(" AND ", w);
    }

    // ---- provider calls --------------------------------------------------------------------

    private static Object query(Uri uri, Object[] args, int iu) {
        String[] proj = iu + 1 < args.length && args[iu + 1] instanceof String[] ? (String[]) args[iu + 1] : null;
        Object[] s = MediaVirtual.selAt(args, iu + 2);
        String sort = null;
        if (s[2] != null) sort = ((Bundle) s[2]).getString("android:query-arg-sql-sort-order");
        else if (iu + 4 < args.length && args[iu + 4] instanceof String) sort = (String) args[iu + 4];
        try {
            synchronized (DownloadVirtual.class) {
                Cursor c = db().query("downloads", proj, where(uri, (String) s[0]), (String[]) s[1], null, null, sort);
                c.getCount();
                return c;
            }
        } catch (RuntimeException e) {
            Diag.log(TAG, "query failed: " + e, null);
            return new MatrixCursor(proj != null && proj.length > 0 ? proj : new String[]{"_id"});
        }
    }

    private static Object insert(Uri uri, Object[] args) throws Exception {
        ContentValues in = null;
        for (Object a : args) if (a instanceof ContentValues) { in = (ContentValues) a; break; }
        if (in == null || in.getAsString("uri") == null) return GuestServices.NOT_HANDLED;
        long id = nextId();
        ContentValues row = new ContentValues();
        StringBuilder headers = new StringBuilder();
        for (String k : in.keySet()) {
            if (k.startsWith("http_header_")) { headers.append(in.getAsString(k)).append('\n'); continue; }
            if (KNOWN.contains(k)) row.put(k, in.getAsString(k));
        }
        row.put("_id", id);
        row.put("headers", headers.toString());
        row.put("status", 190);
        row.put("deleted", 0);
        row.put("current_bytes", 0);
        row.put("total_bytes", -1);
        row.put("lastmod", System.currentTimeMillis());
        synchronized (DownloadVirtual.class) { db().insert("downloads", null, row); }
        persist();
        final ContentValues snap = row;
        POOL.execute(() -> run(id, snap));
        return Uri.parse("content://downloads/my_downloads/" + id);
    }

    private static Object delete(Uri uri, Object[] args, int iu) {
        Object[] s = MediaVirtual.selAt(args, iu + 1);
        List<Object[]> rows = new ArrayList<>();
        synchronized (DownloadVirtual.class) {
            Cursor c = db().query("downloads", new String[]{"_id", "_data", "status"}, where(uri, (String) s[0]), (String[]) s[1], null, null, null);
            try { while (c.moveToNext()) rows.add(new Object[]{c.getLong(0), c.getString(1), c.getInt(2)}); } finally { c.close(); }
        }
        for (Object[] r : rows) {
            long id = (Long) r[0];
            synchronized (CANCELLED) { CANCELLED.add(id); }
            if (r[1] != null) {
                File f = fileOf((String) r[1]);
                if (f != null && f.exists()) f.delete();
            }
            synchronized (DownloadVirtual.class) { db().delete("downloads", "_id=?", new String[]{String.valueOf(id)}); }
        }
        persist();
        return rows.size();
    }

    private static Object update(Uri uri, Object[] args) {
        ContentValues v = null; int vi = -1;
        for (int i = 0; i < args.length; i++) if (args[i] instanceof ContentValues) { v = (ContentValues) args[i]; vi = i; break; }
        if (v == null) return 0;
        Object[] s = MediaVirtual.selAt(args, vi + 1);
        ContentValues ok = new ContentValues();
        for (String k : v.keySet()) if (KNOWN.contains(k) && !k.equals("_data")) ok.put(k, v.getAsString(k));
        if (ok.size() == 0) return 0;
        int n;
        synchronized (DownloadVirtual.class) { n = db().update("downloads", ok, where(uri, (String) s[0]), (String[]) s[1]); }
        persist();
        return n;
    }

    private static Object typeOf(Uri uri) {
        synchronized (DownloadVirtual.class) {
            Cursor c = db().query("downloads", new String[]{"mimetype"}, where(uri, null), null, null, null, null);
            try { return c.moveToFirst() ? c.getString(0) : null; } finally { c.close(); }
        }
    }

    private static File fileOf(String data) {
        if (data == null) return null;
        if (data.startsWith(MediaIndex.VISIBLE + "/")) return new File(root(), data.substring(MediaIndex.VISIBLE.length() + 1));
        return new File(data);
    }

    private static Object open(String n, Uri uri, Object[] args, int iu) throws FileNotFoundException {
        String data;
        synchronized (DownloadVirtual.class) {
            Cursor c = db().query("downloads", new String[]{"_data"}, where(uri, null), null, null, null, null);
            try { data = c.moveToFirst() ? c.getString(0) : null; } finally { c.close(); }
        }
        File f = fileOf(data);
        if (f == null || !f.exists()) throw new FileNotFoundException("No such download: " + uri);
        String mode = "r";
        if ((n.equals("openFile") || n.equals("openAssetFile")) && iu + 1 < args.length && args[iu + 1] instanceof String) mode = (String) args[iu + 1];
        ParcelFileDescriptor pfd = ParcelFileDescriptor.open(f, ParcelFileDescriptor.parseMode(mode));
        return n.equals("openFile") ? pfd : new AssetFileDescriptor(pfd, 0, AssetFileDescriptor.UNKNOWN_LENGTH);
    }

    // ---- the transfer ----------------------------------------------------------------------

    private static boolean cancelled(long id) { synchronized (CANCELLED) { return CANCELLED.contains(id); } }

    private static String clean(String name) {
        name = name.replaceAll("[\\\\/:*?\"<>|\\p{Cntrl}]", "_").trim();
        return name.isEmpty() ? "download" : name;
    }

    private static String dispositionName(String cd) {
        if (cd == null) return null;
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("filename\\*\\s*=\\s*[^']*''([^;]+)", java.util.regex.Pattern.CASE_INSENSITIVE).matcher(cd);
        try { if (m.find()) return java.net.URLDecoder.decode(m.group(1).trim(), "UTF-8"); } catch (Throwable ignored) {}
        m = java.util.regex.Pattern.compile("filename\\s*=\\s*\"?([^\";]+)\"?", java.util.regex.Pattern.CASE_INSENSITIVE).matcher(cd);
        return m.find() ? m.group(1).trim() : null;
    }

    /** Where the guest asked for the file: a hint path, mapped into NekoCore's storage. */
    private static File destination(String hint, String name) {
        File dir;
        if (hint != null && hint.startsWith("file://")) {
            String p = Uri.parse(hint).getPath();
            if (p != null) {
                String rel = null;
                if (p.startsWith(MediaIndex.VISIBLE + "/")) rel = p.substring(MediaIndex.VISIBLE.length() + 1);
                else if (p.startsWith("/sdcard/")) rel = p.substring(8);
                File f = rel == null || rel.startsWith("Android/") ? new File(p) : new File(root(), rel);
                return f;
            }
        }
        dir = new File(root(), "Download");
        return new File(dir, name);
    }

    private static File unique(File f) {
        if (!f.exists()) return f;
        String n = f.getName();
        int dot = n.lastIndexOf('.');
        for (int i = 1; ; i++) {
            File g = new File(f.getParentFile(), dot > 0 ? n.substring(0, dot) + "-" + i + n.substring(dot) : n + "-" + i);
            if (!g.exists()) return g;
        }
    }

    private static void toast(String msg) {
        try {
            new Handler(Looper.getMainLooper()).post(() -> Toast.makeText(BoxCore.get().context(), msg, Toast.LENGTH_LONG).show());
        } catch (Throwable ignored) {}
    }

    private static void run(long id, ContentValues row) {
        File out = null;
        try {
            set(id, "status", 192);
            String url = row.getAsString("uri");
            String hint = row.getAsString("hint");
            HttpURLConnection c = null;
            for (int hop = 0; hop < 10; hop++) {
                c = (HttpURLConnection) new URL(url).openConnection();
                c.setInstanceFollowRedirects(false);
                c.setConnectTimeout(20000);
                c.setReadTimeout(30000);
                String hs = row.getAsString("headers");
                if (hs != null) for (String line : hs.split("\n")) {
                    int i = line.indexOf(':');
                    if (i > 0) c.setRequestProperty(line.substring(0, i).trim(), line.substring(i + 1).trim());
                }
                int code = c.getResponseCode();
                if (code >= 300 && code < 400 && c.getHeaderField("Location") != null) {
                    url = new URL(new URL(url), c.getHeaderField("Location")).toString();
                    c.disconnect();
                    continue;
                }
                if (code != 200) throw new java.io.IOException("HTTP " + code);
                break;
            }
            if (c == null) throw new java.io.IOException("no response");
            String name = dispositionName(c.getHeaderField("Content-Disposition"));
            if (name == null) {
                String path = Uri.parse(url).getLastPathSegment();
                name = path == null ? "download" : path;
            }
            out = unique(destination(hint, clean(name)));
            out.getParentFile().mkdirs();
            String mime = row.getAsString("mimetype");
            if (mime == null || mime.isEmpty()) mime = c.getContentType() == null ? "application/octet-stream" : c.getContentType().split(";")[0].trim();
            long total = c.getContentLengthLong();
            ContentValues start = new ContentValues();
            start.put("total_bytes", total);
            start.put("mimetype", mime);
            start.put("_data", visiblePath(out));
            start.put("local_filename", visiblePath(out));
            synchronized (DownloadVirtual.class) { db().update("downloads", start, "_id=?", new String[]{String.valueOf(id)}); }
            long done = 0, last = 0;
            try (InputStream in = c.getInputStream(); FileOutputStream os = new FileOutputStream(out)) {
                byte[] buf = new byte[64 * 1024];
                int r;
                while ((r = in.read(buf)) > 0) {
                    if (cancelled(id)) { out.delete(); return; }
                    os.write(buf, 0, r);
                    done += r;
                    long now = System.currentTimeMillis();
                    if (now - last > 300) { last = now; set(id, "current_bytes", done); set(id, "lastmod", now); }
                }
            }
            if (cancelled(id)) { out.delete(); return; }
            ContentValues fin = new ContentValues();
            fin.put("current_bytes", done);
            fin.put("total_bytes", done);
            fin.put("status", 200);
            fin.put("lastmod", System.currentTimeMillis());
            synchronized (DownloadVirtual.class) { db().update("downloads", fin, "_id=?", new String[]{String.valueOf(id)}); }
            persist();
            toast("Saved in NekoCore: " + out.getName());
            complete(id);
        } catch (Throwable t) {
            Diag.log(TAG, "download " + id + " failed: " + t, null);
            if (out != null) out.delete();
            if (cancelled(id)) return;
            set(id, "status", 495);
            set(id, "errorMsg", String.valueOf(t.getMessage()));
            persist();
            toast("Download failed: " + t.getMessage());
            complete(id);
        }
    }

    private static String visiblePath(File f) {
        String r = root().getPath();
        return f.getPath().startsWith(r + "/") ? MediaIndex.VISIBLE + "/" + f.getPath().substring(r.length() + 1) : f.getPath();
    }

    private static void complete(long id) {
        try {
            Intent it = new Intent("android.intent.action.DOWNLOAD_COMPLETE").putExtra("extra_download_id", id);
            if (GuestBroadcasts.app() != null) it.setPackage(GuestBroadcasts.app().pkg);
            GuestBroadcasts.deliver(it);
        } catch (Throwable t) { Diag.log(TAG, "complete: " + t, null); }
    }
}
