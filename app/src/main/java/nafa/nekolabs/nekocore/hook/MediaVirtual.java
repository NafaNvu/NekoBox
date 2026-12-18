package nafa.nekolabs.nekocore.hook;

import android.content.ContentValues;
import android.content.res.AssetFileDescriptor;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.database.sqlite.SQLiteDatabase;
import android.graphics.BitmapFactory;
import android.net.Uri;
import android.os.Bundle;
import android.os.ParcelFileDescriptor;
import android.os.SystemClock;
import nafa.nekolabs.nekocore.core.BoxCore;
import nafa.nekolabs.nekocore.core.Diag;
import nafa.nekolabs.nekocore.core.MediaIndex;
import java.io.File;
import java.io.FileNotFoundException;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * MediaStore for guests: content://media/... is answered from an in-memory SQLite table built from
 * the NekoCore storage, so galleries see NekoCore's files and never the phone's own photos.
 * The guest's own selection/sort SQL runs unchanged against that table.
 */
final class MediaVirtual {
    private static final String TAG = "NEKO.Media";
    private static final String CREATE = "CREATE TABLE files(_id INTEGER PRIMARY KEY, _data TEXT, _display_name TEXT, _size INTEGER,"
            + " mime_type TEXT, media_type INTEGER, date_added INTEGER, date_modified INTEGER, datetaken INTEGER, title TEXT,"
            + " bucket_id INTEGER, bucket_display_name TEXT, relative_path TEXT, width INTEGER, height INTEGER, duration INTEGER,"
            + " is_pending INTEGER DEFAULT 0, volume_name TEXT DEFAULT 'external_primary', orientation INTEGER DEFAULT 0,"
            + " is_trashed INTEGER DEFAULT 0, is_favorite INTEGER DEFAULT 0, owner_package_name TEXT, artist TEXT, album TEXT,"
            + " format INTEGER DEFAULT 0, is_music INTEGER DEFAULT 0)";

    private static SQLiteDatabase db;
    private static long lastScan;
    private static final Map<String, int[]> DIMS = new HashMap<>();

    private MediaVirtual() {}

    private static final class Target { boolean ok, empty; int mtype = -1; long id = -1; String base; }

    private static File root() { return BoxCore.get().sharedStorage(); }

    private static int uriIndex(Object[] args) {
        if (args != null) for (int i = 0; i < args.length; i++)
            if (args[i] instanceof Uri && "media".equals(((Uri) args[i]).getAuthority())) return i;
        return -1;
    }

    static boolean wants(Object[] args) { return uriIndex(args) >= 0; }

    static Object handle(Method m, Object[] args) throws Throwable {
        int iu = uriIndex(args);
        if (iu < 0) return GuestServices.NOT_HANDLED;
        Uri uri = (Uri) args[iu];
        String n = m.getName();
        try {
            switch (n) {
                case "query": return query(uri, args, iu);
                case "openFile": case "openAssetFile": case "openTypedAssetFile": return open(n, uri, args, iu);
                case "insert": return insert(uri, args, iu);
                case "delete": return delete(uri, args, iu);
                case "update": return update(uri, args, iu);
                default: return GuestServices.NOT_HANDLED;
            }
        } catch (FileNotFoundException e) {
            throw e;
        } catch (Throwable t) {
            Diag.e(TAG, n + " failed", t);
            return n.equals("query") ? new MatrixCursor(new String[]{"_id"}) : GuestServices.NOT_HANDLED;
        }
    }

    // ---- table ----------------------------------------------------------------------------

    private static synchronized SQLiteDatabase db(boolean force) {
        long now = SystemClock.uptimeMillis();
        if (db == null) { db = SQLiteDatabase.create(null); db.execSQL(CREATE); force = true; }
        if (force || now - lastScan > 2000) { rescan(); lastScan = now; }
        return db;
    }

    private static void rescan() {
        db.beginTransaction();
        try {
            db.execSQL("DELETE FROM files");
            for (MediaIndex.Entry e : MediaIndex.scan(root())) addRow(e);
            db.setTransactionSuccessful();
        } finally { db.endTransaction(); }
    }

    private static void addRow(MediaIndex.Entry e) {
        int slash = e.rel.lastIndexOf('/');
        String dir = slash >= 0 ? e.rel.substring(0, slash + 1) : "";
        String bucket = slash >= 0 ? e.rel.substring(0, slash) : "";
        int dot = e.name.lastIndexOf('.');
        ContentValues v = new ContentValues();
        v.put("_id", e.id);
        v.put("_data", MediaIndex.VISIBLE + "/" + e.rel);
        v.put("_display_name", e.name);
        v.put("title", dot > 0 ? e.name.substring(0, dot) : e.name);
        v.put("_size", e.size);
        v.put("mime_type", e.mime);
        v.put("media_type", e.type);
        v.put("date_added", e.mtime);
        v.put("date_modified", e.mtime);
        v.put("datetaken", e.mtime * 1000);
        v.put("relative_path", dir);
        v.put("bucket_id", MediaIndex.idFor(bucket));
        v.put("bucket_display_name", bucket.isEmpty() ? "0" : bucket.substring(bucket.lastIndexOf('/') + 1));
        if (e.type == 1) {
            String key = e.rel + "@" + e.mtime;
            int[] d = DIMS.get(key);
            if (d == null) {
                BitmapFactory.Options o = new BitmapFactory.Options();
                o.inJustDecodeBounds = true;
                BitmapFactory.decodeFile(new File(root(), e.rel).getPath(), o);
                d = new int[]{Math.max(o.outWidth, 0), Math.max(o.outHeight, 0)};
                DIMS.put(key, d);
            }
            v.put("width", d[0]);
            v.put("height", d[1]);
        }
        db.insertWithOnConflict("files", null, v, SQLiteDatabase.CONFLICT_REPLACE);
    }

    private static Target target(Uri u) {
        Target t = new Target();
        List<String> s = u.getPathSegments();
        if (s.size() < 2 || !s.get(0).startsWith("external")) return t;
        t.ok = true;
        String vol = s.get(0), kind = s.get(1), last = s.get(s.size() - 1);
        if (last.matches("\\d{1,18}")) t.id = Long.parseLong(last);
        switch (kind) {
            case "file":
                t.base = "content://media/" + vol + "/file";
                break;
            case "images": case "video": case "audio":
                t.mtype = kind.equals("images") ? 1 : kind.equals("video") ? 3 : 2;
                if (s.size() < 3 || !s.get(2).equals("media")) t.empty = true; // thumbnails, albums, artists...
                t.base = "content://media/" + vol + "/" + kind + "/media";
                break;
            default:
                t.empty = true;
        }
        return t;
    }

    /** Selection/args from either a legacy (String, String[]) pair or an extras Bundle, starting at idx. */
    static Object[] selAt(Object[] args, int idx) {
        Object x = idx < args.length ? args[idx] : null;
        if (x instanceof Bundle) {
            Bundle b = (Bundle) x;
            return new Object[]{b.getString("android:query-arg-sql-selection"), b.getStringArray("android:query-arg-sql-selection-args"), b};
        }
        return new Object[]{x instanceof String ? x : null, idx + 1 < args.length && args[idx + 1] instanceof String[] ? args[idx + 1] : null, null};
    }

    private static String where(Target t, String sel) {
        List<String> w = new ArrayList<>();
        if (t.mtype >= 0) w.add("media_type=" + t.mtype);
        if (t.id >= 0) w.add("_id=" + t.id);
        if (sel != null && !sel.isEmpty()) w.add("(" + sel + ")");
        return w.isEmpty() ? null : String.join(" AND ", w);
    }

    // ---- operations -----------------------------------------------------------------------

    private static Object query(Uri uri, Object[] args, int iu) {
        Target t = target(uri);
        if (!t.ok) return GuestServices.NOT_HANDLED;
        String[] proj = iu + 1 < args.length && args[iu + 1] instanceof String[] ? (String[]) args[iu + 1] : null;
        if (t.empty) return new MatrixCursor(proj != null && proj.length > 0 ? proj : new String[]{"_id"});
        Object[] s = selAt(args, iu + 2);
        String sel = (String) s[0], sort = null, limit = null;
        String[] sa = (String[]) s[1];
        if (s[2] != null) {
            Bundle b = (Bundle) s[2];
            sort = b.getString("android:query-arg-sql-sort-order");
            String[] cols = b.getStringArray("android:query-arg-sort-columns");
            if (sort == null && cols != null && cols.length > 0)
                sort = String.join(",", cols) + (b.getInt("android:query-arg-sort-direction", 0) == 1 ? " DESC" : " ASC");
            int lim = b.getInt("android:query-arg-limit", -1), off = b.getInt("android:query-arg-offset", 0);
            if (lim >= 0) limit = off > 0 ? off + "," + lim : String.valueOf(lim);
        } else if (iu + 4 < args.length && args[iu + 4] instanceof String) {
            sort = (String) args[iu + 4];
        }
        try {
            Cursor c;
            synchronized (MediaVirtual.class) {
                c = db(false).query(false, "files", proj, where(t, sel), sa, null, null, sort, limit);
                c.getCount(); // run it while we hold the lock
            }
            return c;
        } catch (RuntimeException e) {
            Diag.log(TAG, "query failed: " + e, null);
            return new MatrixCursor(proj != null && proj.length > 0 ? proj : new String[]{"_id"});
        }
    }

    private static File fileFor(long id) {
        synchronized (MediaVirtual.class) {
            Cursor c = db(false).rawQuery("SELECT _data FROM files WHERE _id=?", new String[]{String.valueOf(id)});
            try {
                if (!c.moveToFirst()) return null;
                String d = c.getString(0);
                return new File(root(), d.substring(MediaIndex.VISIBLE.length() + 1));
            } finally { c.close(); }
        }
    }

    private static Object open(String n, Uri uri, Object[] args, int iu) throws FileNotFoundException {
        Target t = target(uri);
        if (!t.ok) return GuestServices.NOT_HANDLED;
        File f = t.id >= 0 ? fileFor(t.id) : null;
        if (f == null || !f.exists()) throw new FileNotFoundException("No such media: " + uri);
        String mode = "r";
        if (n.equals("openFile") || n.equals("openAssetFile")) {
            if (iu + 1 < args.length && args[iu + 1] instanceof String) mode = (String) args[iu + 1];
        }
        ParcelFileDescriptor pfd = ParcelFileDescriptor.open(f, ParcelFileDescriptor.parseMode(mode));
        return n.equals("openFile") ? pfd : new AssetFileDescriptor(pfd, 0, AssetFileDescriptor.UNKNOWN_LENGTH);
    }

    private static String cleanDir(String rel) {
        StringBuilder sb = new StringBuilder();
        for (String p : rel.split("/")) if (!p.isEmpty() && !p.equals(".") && !p.equals("..")) sb.append(p).append('/');
        return sb.toString();
    }

    private static Object insert(Uri uri, Object[] args, int iu) throws Exception {
        Target t = target(uri);
        if (!t.ok || t.empty) return GuestServices.NOT_HANDLED;
        ContentValues v = null;
        for (Object a : args) if (a instanceof ContentValues) { v = (ContentValues) a; break; }
        if (v == null) v = new ContentValues();
        String name = v.getAsString("_display_name"), mime = v.getAsString("mime_type");
        String rel = v.getAsString("relative_path"), data = v.getAsString("_data");
        if (data != null) {
            String d = data.replace("/sdcard/", MediaIndex.VISIBLE + "/");
            if (d.startsWith(MediaIndex.VISIBLE + "/")) {
                d = d.substring(MediaIndex.VISIBLE.length() + 1);
                int sl = d.lastIndexOf('/');
                rel = sl >= 0 ? d.substring(0, sl + 1) : "";
                if (name == null) name = d.substring(sl + 1);
            }
        }
        if (name == null) name = "file_" + System.currentTimeMillis();
        name = name.replace("/", "_");
        if (rel == null) rel = t.mtype == 1 ? "Pictures/" : t.mtype == 3 ? "Movies/" : t.mtype == 2 ? "Music/" : "Download/";
        rel = cleanDir(rel);
        File dir = new File(root(), rel);
        dir.mkdirs();
        File f = new File(dir, name);
        for (int i = 1; f.exists(); i++) {
            int dot = name.lastIndexOf('.');
            f = new File(dir, dot > 0 ? name.substring(0, dot) + " (" + i + ")" + name.substring(dot) : name + " (" + i + ")");
        }
        f.createNewFile();
        MediaIndex.Entry e = MediaIndex.entry(root(), rel + f.getName());
        if (e == null) return GuestServices.NOT_HANDLED;
        synchronized (MediaVirtual.class) { db(true); }
        return Uri.parse(t.base + "/" + e.id);
    }

    private static List<Object[]> matched(Target t, String sel, String[] sa) {
        List<Object[]> out = new ArrayList<>();
        synchronized (MediaVirtual.class) {
            Cursor c = db(false).query("files", new String[]{"_id", "_data"}, where(t, sel), sa, null, null, null);
            try { while (c.moveToNext()) out.add(new Object[]{c.getLong(0), c.getString(1)}); } finally { c.close(); }
        }
        return out;
    }

    private static Object delete(Uri uri, Object[] args, int iu) {
        Target t = target(uri);
        if (!t.ok || t.empty) return GuestServices.NOT_HANDLED;
        Object[] s = selAt(args, iu + 1);
        int n = 0;
        for (Object[] r : matched(t, (String) s[0], (String[]) s[1])) {
            File f = new File(root(), ((String) r[1]).substring(MediaIndex.VISIBLE.length() + 1));
            if (f.delete() || !f.exists()) n++;
        }
        synchronized (MediaVirtual.class) { db(true); }
        return n;
    }

    private static Object update(Uri uri, Object[] args, int iu) {
        Target t = target(uri);
        if (!t.ok || t.empty) return GuestServices.NOT_HANDLED;
        ContentValues v = null;
        for (Object a : args) if (a instanceof ContentValues) { v = (ContentValues) a; break; }
        int vi = -1;
        for (int i = 0; i < args.length; i++) if (args[i] == v) vi = i;
        Object[] s = selAt(args, vi + 1);
        List<Object[]> rows = matched(t, (String) s[0], (String[]) s[1]);
        if (v != null && v.containsKey("_display_name") && rows.size() == 1) {
            File f = new File(root(), ((String) rows.get(0)[1]).substring(MediaIndex.VISIBLE.length() + 1));
            String nn = v.getAsString("_display_name");
            if (nn != null && !nn.contains("/") && !nn.equals(f.getName())) f.renameTo(new File(f.getParentFile(), nn));
        }
        synchronized (MediaVirtual.class) { db(true); }
        return rows.size();
    }
}
