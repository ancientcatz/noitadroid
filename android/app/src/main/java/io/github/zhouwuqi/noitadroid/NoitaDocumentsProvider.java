package io.github.zhouwuqi.noitadroid;

import android.content.res.AssetFileDescriptor;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.graphics.Point;
import android.os.CancellationSignal;
import android.os.ParcelFileDescriptor;
import android.provider.DocumentsContract;
import android.provider.DocumentsContract.Document;
import android.provider.DocumentsContract.Root;
import android.provider.DocumentsProvider;
import android.webkit.MimeTypeMap;

import java.io.File;
import java.io.FileNotFoundException;
import java.io.IOException;

/**
 * Exposes the app's own user-data directory (getFilesDir(): Game/ installations, game/ device-built code,
 * fmod/ imported FMOD, save/ when the game data lives in-tree, Logs, etc.) as a document tree, so Android's
 * Files app and third-party file managers that implement document-provider integration can browse and manage
 * it -- read and write files, create and rename directories, copy in and out, delete -- with streaming I/O,
 * no root, no Shizuku, no ADB, and no MANAGE_EXTERNAL_STORAGE.
 *
 * Authority: io.github.zhouwuqi.noitadroid.documents (registered in AndroidManifest.xml). The root document
 * is "root"; descendants are "root/<relative-path>". The exposed tree is the real app-managed data dir, not a
 * duplicate: no relocation of game files or saves. See docs/research/storage-layout.md.
 */
public final class NoitaDocumentsProvider extends DocumentsProvider {
    private static final String ROOT_ID = "root";
    private static final String[] DEFAULT_PROJECTION = new String[]{
            Document.COLUMN_DOCUMENT_ID, Document.COLUMN_MIME_TYPE, Document.COLUMN_DISPLAY_NAME,
            Document.COLUMN_LAST_MODIFIED, Document.COLUMN_FLAGS, Document.COLUMN_SIZE};

    @Override
    public boolean onCreate() {
        return rootDir().isDirectory();  // the app's files/ dir always exists
    }

    private File rootDir() {
        return getContext().getFilesDir();
    }

    /** "root" -> the root dir; "root/Game/.../libnoita.so" -> that file under the root. */
    private File fileForDocId(String docId) throws FileNotFoundException {
        File root = rootDir();
        if (docId.equals(ROOT_ID)) return root;
        if (!docId.startsWith(ROOT_ID + "/")) throw new FileNotFoundException(docId);
        File f = new File(root, docId.substring(ROOT_ID.length() + 1));
        try {
            String rootPath = root.getCanonicalPath(), fPath = f.getCanonicalPath();
            if (!fPath.equals(rootPath) && !fPath.startsWith(rootPath + File.separator)) {
                throw new FileNotFoundException(docId);  // no traversal outside the root
            }
        } catch (IOException e) {
            throw new FileNotFoundException(docId);
        }
        return f;
    }

    private static String docIdForFile(File root, File f) {
        String rel = root.toPath().relativize(f.toPath()).toString().replace(File.separator, "/");
        return rel.isEmpty() ? ROOT_ID : ROOT_ID + "/" + rel;
    }

    private static String mime(File f) {
        if (f.isDirectory()) return Document.MIME_TYPE_DIR;
        String ext = extOf(f.getName());
        String m = ext != null ? MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) : null;
        return m != null ? m : "application/octet-stream";
    }

    private static String extOf(String name) {
        int i = name.lastIndexOf('.');
        return i >= 0 && i < name.length() - 1 ? name.substring(i + 1).toLowerCase() : null;
    }

    private int flags(File f) {
        if (f.isDirectory()) {
            return Document.FLAG_DIR_SUPPORTS_CREATE | Document.FLAG_SUPPORTS_DELETE | Document.FLAG_SUPPORTS_RENAME;
        }
        int fl = Document.FLAG_SUPPORTS_DELETE | Document.FLAG_SUPPORTS_RENAME | Document.FLAG_SUPPORTS_WRITE;
        return fl;
    }

    @Override
    public Cursor queryRoots(String[] projection) {
        MatrixCursor c = new MatrixCursor(new String[]{
                Root.COLUMN_ROOT_ID, Root.COLUMN_FLAGS, Root.COLUMN_ICON, Root.COLUMN_TITLE,
                Root.COLUMN_SUMMARY, Root.COLUMN_DOCUMENT_ID, Root.COLUMN_AVAILABLE_BYTES});
        MatrixCursor.RowBuilder row = c.newRow();
        row.add(Root.COLUMN_ROOT_ID, ROOT_ID);
        row.add(Root.COLUMN_FLAGS, Root.FLAG_LOCAL_ONLY | Root.FLAG_SUPPORTS_CREATE
                | Root.FLAG_SUPPORTS_RECENTS);
        row.add(Root.COLUMN_ICON, R.mipmap.ic_app);
        row.add(Root.COLUMN_TITLE, "noitadroid");
        row.add(Root.COLUMN_SUMMARY, "App data: game code, saves, FMOD, logs");
        row.add(Root.COLUMN_DOCUMENT_ID, ROOT_ID);
        row.add(Root.COLUMN_AVAILABLE_BYTES, rootDir().getFreeSpace());
        return c;
    }

    @Override
    public Cursor queryDocument(String docId, String[] projection) throws FileNotFoundException {
        MatrixCursor c = new MatrixCursor(resolveProjection(projection));
        includeFile(c, docId, fileForDocId(docId));
        return c;
    }

    @Override
    public Cursor queryChildDocuments(String parentDocId, String[] projection, String sortOrder)
            throws FileNotFoundException {
        File parent = fileForDocId(parentDocId);
        MatrixCursor c = new MatrixCursor(resolveProjection(projection));
        File[] kids = parent.listFiles();
        if (kids != null) for (File k : kids) includeFile(c, docIdForFile(rootDir(), k), k);
        return c;
    }

    @Override
    public boolean isChildDocument(String parentDocId, String docId) {
        try {
            File parent = fileForDocId(parentDocId), child = fileForDocId(docId);
            return child.toPath().toAbsolutePath().startsWith(parent.toPath().toAbsolutePath());
        } catch (FileNotFoundException e) {
            return false;
        }
    }

    @Override
    public ParcelFileDescriptor openDocument(String docId, String mode, CancellationSignal signal)
            throws FileNotFoundException {
        File f = fileForDocId(docId);
        int modeBits = ParcelFileDescriptor.parseMode(mode);
        return ParcelFileDescriptor.open(f, modeBits);
    }

    @Override
    public String createDocument(String parentDocId, String mimeType, String displayName)
            throws FileNotFoundException {
        File parent = fileForDocId(parentDocId);
        File f = new File(parent, displayName);
        // Disallow overwrite through createDocument (use openDocument for writes).
        if (Document.MIME_TYPE_DIR.equals(mimeType)) {
            if (!f.mkdir() && !f.isDirectory()) throw new IllegalArgumentException("can't create " + displayName);
        } else if (!f.exists()) {
            try {
                if (!f.createNewFile()) throw new IllegalArgumentException("can't create " + displayName);
            } catch (IOException e) {
                throw new IllegalArgumentException("can't create " + displayName + ": " + e.getMessage());
            }
        }
        return docIdForFile(rootDir(), f);
    }

    @Override
    public void deleteDocument(String docId) throws FileNotFoundException {
        File f = fileForDocId(docId);
        if (f.equals(rootDir()) || !f.exists()) throw new FileNotFoundException(docId);
        deleteTree(f);
    }

    @Override
    public String renameDocument(String docId, String displayName) throws FileNotFoundException {
        File f = fileForDocId(docId);
        if (f.equals(rootDir())) throw new IllegalArgumentException("can't rename the root");
        File dest = new File(f.getParentFile(), displayName);
        if (!f.renameTo(dest)) throw new IllegalStateException("can't rename to " + displayName);
        return docIdForFile(rootDir(), dest);
    }

    private static void deleteTree(File f) {
        File[] kids = f.isDirectory() ? f.listFiles() : null;
        if (kids != null) for (File k : kids) deleteTree(k);
        f.delete();
    }

    private void includeFile(MatrixCursor c, String docId, File f) {
        MatrixCursor.RowBuilder row = c.newRow();
        row.add(Document.COLUMN_DOCUMENT_ID, docId);
        row.add(Document.COLUMN_DISPLAY_NAME, f.getName().isEmpty() ? "noitadroid" : f.getName());
        row.add(Document.COLUMN_MIME_TYPE, mime(f));
        row.add(Document.COLUMN_LAST_MODIFIED, f.lastModified());
        row.add(Document.COLUMN_FLAGS, flags(f));
        row.add(Document.COLUMN_SIZE, f.isDirectory() ? null : f.length());
    }

    private static String[] resolveProjection(String[] projection) {
        return projection == null ? DEFAULT_PROJECTION : projection;
    }
}
