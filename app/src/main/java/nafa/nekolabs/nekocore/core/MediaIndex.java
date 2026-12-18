package nafa.nekolabs.nekocore.core;

import android.webkit.MimeTypeMap;
import java.io.File;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Lists the files of the NekoCore-wide storage as media entries. Shared by the host UI and guest processes. */
public final class MediaIndex {
    /** How guests see the storage root; the native layer maps it to the real NekoCore storage dir. */
    public static final String VISIBLE = "/storage/emulated/0";

    public static final class Entry {
        public long id;
        public String rel, name, mime;
        public long size, mtime; // mtime in seconds
        public int type;         // 0 other, 1 image, 2 audio, 3 video
    }

    private MediaIndex() {}

    public static long idFor(String rel) { return (rel.hashCode() & 0x7fffffffL) + 1; }

    public static int typeOf(String mime) {
        if (mime == null) return 0;
        if (mime.startsWith("image/")) return 1;
        if (mime.startsWith("audio/")) return 2;
        if (mime.startsWith("video/")) return 3;
        return 0;
    }

    public static String mimeOf(String name) {
        int dot = name.lastIndexOf('.');
        if (dot >= 0) {
            String m = MimeTypeMap.getSingleton().getMimeTypeFromExtension(name.substring(dot + 1).toLowerCase(Locale.ROOT));
            if (m != null) return m;
        }
        return "application/octet-stream";
    }

    public static Entry entry(File root, String rel) {
        File f = new File(root, rel);
        if (!f.isFile()) return null;
        Entry e = new Entry();
        e.rel = rel;
        e.name = f.getName();
        e.mime = mimeOf(e.name);
        e.type = typeOf(e.mime);
        e.size = f.length();
        e.mtime = f.lastModified() / 1000;
        e.id = idFor(rel);
        return e;
    }

    public static List<Entry> scan(File root) {
        List<Entry> out = new ArrayList<>();
        ArrayDeque<String> dirs = new ArrayDeque<>();
        dirs.add("");
        int guard = 0;
        while (!dirs.isEmpty() && guard++ < 5000) {
            String rel = dirs.poll();
            File[] fs = new File(root, rel).listFiles();
            if (fs == null) continue;
            for (File f : fs) {
                String n = f.getName();
                if (n.startsWith(".")) continue;
                String r = rel.isEmpty() ? n : rel + "/" + n;
                if (f.isDirectory()) {
                    if (r.split("/").length < 12) dirs.add(r);
                } else {
                    Entry e = entry(root, r);
                    if (e != null) out.add(e);
                }
            }
        }
        return out;
    }

    public static String uriFor(Entry e) {
        String kind = e.type == 1 ? "images/media" : e.type == 3 ? "video/media" : e.type == 2 ? "audio/media" : "file";
        return "content://media/external/" + kind + "/" + e.id;
    }

    public static boolean matches(String mime, String[] filters) {
        if (filters == null || filters.length == 0) return true;
        for (String f : filters) {
            if (f == null || f.equals("*/*") || f.equals("*")) return true;
            if (f.endsWith("/*") ? mime.startsWith(f.substring(0, f.length() - 1)) : mime.equals(f)) return true;
        }
        return false;
    }
}
