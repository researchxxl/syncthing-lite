package net.syncthing.encrypted;

import android.content.*;
import android.database.*;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.OpenableColumns;
import android.webkit.MimeTypeMap;
import java.io.*;
import java.util.Locale;

public final class PreviewProvider extends ContentProvider {
  public boolean onCreate() {
    return true;
  }

  static String mime(String name) {
    String type =
        MimeTypeMap.getSingleton()
            .getMimeTypeFromExtension(
                name.substring(name.lastIndexOf('.') + 1).toLowerCase(Locale.ROOT));
    return type == null ? "application/octet-stream" : type;
  }

  public String getType(Uri u) {
    return mime(u.getLastPathSegment());
  }

  File file(Uri u) {
    String id = u.getPathSegments().get(0);
    if (!id.matches("[0-9a-f-]{36}")) throw new SecurityException();
    return new File(getContext().getCacheDir(), "preview/" + id);
  }

  public ParcelFileDescriptor openFile(Uri u, String mode) throws FileNotFoundException {
    if (!"r".equals(mode)) throw new SecurityException();
    return ParcelFileDescriptor.open(file(u), ParcelFileDescriptor.MODE_READ_ONLY);
  }

  public Cursor query(Uri u, String[] fields, String sel, String[] args, String sort) {
    if (fields == null) fields = new String[] {OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE};
    MatrixCursor c = new MatrixCursor(fields);
    MatrixCursor.RowBuilder row = c.newRow();
    for (String field : fields)
      row.add(
          OpenableColumns.DISPLAY_NAME.equals(field)
              ? u.getLastPathSegment()
              : OpenableColumns.SIZE.equals(field) ? Long.valueOf(file(u).length()) : null);
    return c;
  }

  public Uri insert(Uri u, ContentValues v) {
    throw new UnsupportedOperationException();
  }

  public int delete(Uri u, String s, String[] a) {
    throw new UnsupportedOperationException();
  }

  public int update(Uri u, ContentValues v, String s, String[] a) {
    throw new UnsupportedOperationException();
  }
}
