package nafa.nekolabs.nekocore.core;

import android.content.res.AssetFileDescriptor;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.os.CancellationSignal;
import android.os.ParcelFileDescriptor;
import android.provider.DocumentsContract.Document;
import android.provider.DocumentsContract.Root;
import android.provider.DocumentsProvider;
import android.webkit.MimeTypeMap;
import java.io.File;
import java.io.FileNotFoundException;

/** Exposes NekoCore's own storage through the Storage Access Framework (tree pickers, "save as" dialogs). */
public class NekoDocuments extends DocumentsProvider {
    public static final String AUTHORITY = "nafa.nekolabs.nekocore.documents";
    private static final String ROOT = "root";
    private static final String[] ROOT_COLS = {Root.COLUMN_ROOT_ID, Root.COLUMN_FLAGS, Root.COLUMN_TITLE, Root.COLUMN_DOCUMENT_ID, Root.COLUMN_ICON, Root.COLUMN_SUMMARY};
    private static final String[] DOC_COLS = {Document.COLUMN_DOCUMENT_ID, Document.COLUMN_MIME_TYPE, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_LAST_MODIFIED, Document.COLUMN_FLAGS, Document.COLUMN_SIZE};

    @Override public boolean onCreate() { return true; }

    private static File base() { return BoxCore.get().sharedStorage(); }

    private static File fileFor(String id) throws FileNotFoundException {
        if (id == null || !id.startsWith(ROOT)) throw new FileNotFoundException(String.valueOf(id));
        String rel = id.length() > ROOT.length() ? id.substring(ROOT.length() + 1) : "";
        File b = base();
        File f = rel.isEmpty() ? b : new File(b, rel);
        try {
            if (!f.getCanonicalPath().startsWith(b.getCanonicalPath())) throw new FileNotFoundException(id);
        } catch (java.io.IOException e) { throw new FileNotFoundException(id); }
        return f;
    }

    private static String idFor(File f) {
        String b = base().getPath();
        String p = f.getPath();
        if (p.length() <= b.length()) return ROOT;
        return ROOT + "/" + p.substring(b.length() + 1);
    }

    private static String mimeOf(File f) {
        if (f.isDirectory()) return Document.MIME_TYPE_DIR;
        String n = f.getName();
        int i = n.lastIndexOf('.');
        if (i >= 0) {
            String m = MimeTypeMap.getSingleton().getMimeTypeFromExtension(n.substring(i + 1).toLowerCase());
            if (m != null) return m;
        }
        return "application/octet-stream";
    }

    private void row(MatrixCursor c, File f) {
        int flags = Document.FLAG_SUPPORTS_DELETE | Document.FLAG_SUPPORTS_RENAME | Document.FLAG_SUPPORTS_WRITE;
        if (f.isDirectory()) flags |= Document.FLAG_DIR_SUPPORTS_CREATE;
        MatrixCursor.RowBuilder r = c.newRow();
        r.add(Document.COLUMN_DOCUMENT_ID, idFor(f));
        r.add(Document.COLUMN_MIME_TYPE, mimeOf(f));
        r.add(Document.COLUMN_DISPLAY_NAME, f.equals(base()) ? "NekoCore storage" : f.getName());
        r.add(Document.COLUMN_LAST_MODIFIED, f.lastModified());
        r.add(Document.COLUMN_FLAGS, flags);
        r.add(Document.COLUMN_SIZE, f.length());
    }

    @Override public Cursor queryRoots(String[] projection) {
        MatrixCursor c = new MatrixCursor(projection != null ? projection : ROOT_COLS);
        MatrixCursor.RowBuilder r = c.newRow();
        r.add(Root.COLUMN_ROOT_ID, "nekocore");
        r.add(Root.COLUMN_FLAGS, Root.FLAG_SUPPORTS_CREATE | Root.FLAG_LOCAL_ONLY);
        r.add(Root.COLUMN_TITLE, "NekoCore");
        r.add(Root.COLUMN_DOCUMENT_ID, ROOT);
        r.add(Root.COLUMN_ICON, android.R.drawable.ic_menu_save);
        r.add(Root.COLUMN_SUMMARY, "NekoCore storage");
        return c;
    }

    @Override public Cursor queryDocument(String id, String[] projection) throws FileNotFoundException {
        MatrixCursor c = new MatrixCursor(projection != null ? projection : DOC_COLS);
        row(c, fileFor(id));
        return c;
    }

    @Override public Cursor queryChildDocuments(String parent, String[] projection, String sortOrder) throws FileNotFoundException {
        MatrixCursor c = new MatrixCursor(projection != null ? projection : DOC_COLS);
        File[] kids = fileFor(parent).listFiles();
        if (kids != null) for (File k : kids) row(c, k);
        return c;
    }

    @Override public ParcelFileDescriptor openDocument(String id, String mode, CancellationSignal signal) throws FileNotFoundException {
        return ParcelFileDescriptor.open(fileFor(id), ParcelFileDescriptor.parseMode(mode));
    }

    @Override public String createDocument(String parent, String mime, String name) throws FileNotFoundException {
        File dir = fileFor(parent);
        File f = new File(dir, name);
        int n = 1;
        String stem = name, ext = "";
        int dot = name.lastIndexOf('.');
        if (dot > 0) { stem = name.substring(0, dot); ext = name.substring(dot); }
        while (f.exists()) f = new File(dir, stem + " (" + (n++) + ")" + ext);
        try {
            if (Document.MIME_TYPE_DIR.equals(mime)) { if (!f.mkdirs()) throw new FileNotFoundException(name); }
            else if (!f.createNewFile()) throw new FileNotFoundException(name);
        } catch (java.io.IOException e) { throw new FileNotFoundException(e.toString()); }
        return idFor(f);
    }

    @Override public void deleteDocument(String id) throws FileNotFoundException {
        File f = fileFor(id);
        if (f.equals(base())) throw new FileNotFoundException("root");
        deleteTree(f);
    }

    private static void deleteTree(File f) {
        File[] k = f.listFiles();
        if (k != null) for (File c : k) deleteTree(c);
        f.delete();
    }

    @Override public String renameDocument(String id, String name) throws FileNotFoundException {
        File f = fileFor(id);
        File t = new File(f.getParentFile(), name);
        if (!f.renameTo(t)) throw new FileNotFoundException(name);
        return idFor(t);
    }

    @Override public boolean isChildDocument(String parent, String doc) {
        return doc.equals(parent) || doc.startsWith(parent + "/");
    }

    @Override public String getDocumentType(String id) throws FileNotFoundException { return mimeOf(fileFor(id)); }
}
