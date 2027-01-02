package io.github.quietmaple4827.gable;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.database.Cursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;

import java.io.File;
import java.io.FileNotFoundException;

/**
 * Lends Android's phone service the one file it needs to send a picture message. Not exported:
 * only something Android has granted that one address can open it.
 */
public final class MmsFiles extends ContentProvider {
    static File folder(android.content.Context context) {
        return new File(context.getCacheDir(), "mms");
    }

    @Override
    public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
        String name = uri.getLastPathSegment();
        if (name == null || !name.matches("[a-z0-9]+\\.pdu")) throw new FileNotFoundException();
        return ParcelFileDescriptor.open(new File(folder(getContext()), name),
                ParcelFileDescriptor.MODE_READ_ONLY);
    }

    @Override public boolean onCreate() { return true; }
    @Override public Cursor query(Uri u, String[] p, String s, String[] a, String o) { return null; }
    @Override public String getType(Uri uri) { return "application/vnd.wap.mms-message"; }
    @Override public Uri insert(Uri uri, ContentValues values) { return null; }
    @Override public int delete(Uri uri, String s, String[] a) { return 0; }
    @Override public int update(Uri uri, ContentValues v, String s, String[] a) { return 0; }
}
