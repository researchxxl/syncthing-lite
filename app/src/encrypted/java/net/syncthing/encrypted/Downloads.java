package net.syncthing.encrypted;

import static android.provider.MediaStore.MediaColumns.*;

import android.content.*;
import android.database.Cursor;
import android.net.Uri;
import android.os.*;
import android.provider.MediaStore;
import java.io.*;
import java.util.*;

// Track only copies created by this app in public Downloads. Never traverse or
// remove a directory in shared storage, which can also contain unrelated files.
final class Downloads {
  static final String BASE = "Download/Syncthing/";
  final Context ctx;
  final ContentResolver resolver;
  final SharedPreferences records;
  final String id;

  Downloads(Context context, String share) {
    ctx = context;
    id = share;
    resolver = ctx.getContentResolver();
    records = ctx.getSharedPreferences("copies-" + share, 0);
  }

  String directory(String path) {
    return BASE + id + "/" + path.substring(0, path.lastIndexOf('/') + 1);
  }

  List<String> copies(String path) {
    List<String> result = new ArrayList<>();
    for (String key : records.getAll().keySet())
      if (path.isEmpty() || path.endsWith("/") ? key.startsWith(path) : key.equals(path))
        result.add(key);
    return result;
  }

  Uri find(String path) throws IOException {
    String ref = records.getString(path, null);
    if (ref == null) return null;
    Uri uri = Uri.parse(ref);
    try (Cursor cursor =
        resolver.query(uri, new String[] {RELATIVE_PATH, OWNER_PACKAGE_NAME}, null, null, null)) {
      if (cursor == null) throw new IOException("Downloads unavailable");
      if (cursor.moveToFirst()
          && directory(path).equals(cursor.getString(0))
          && ctx.getPackageName().equals(cursor.getString(1))) return uri;
    }
    records.edit().remove(path).apply();
    return null;
  }

  void checkDestination() throws IOException {
    for (String other : SyncPlan.ids(ctx)) {
      String root = SyncPlan.load(ctx, other).location.toLowerCase(Locale.ROOT) + "/";
      String dest = (BASE + id + "/").toLowerCase(Locale.ROOT);
      if (root.startsWith(dest) || dest.startsWith(root))
        throw new IOException("Download location overlaps a synced folder");
    }
  }

  boolean save(Engine e, String path, Engine.Progress progress) throws Exception {
    if (!e.selected.id.equals(id)) throw new IOException("Folder changed");
    checkDestination();
    if (find(path) != null) return false;
    try (InputStream input =
        new ParcelFileDescriptor.AutoCloseInputStream(e.download(path, progress))) {
      if (!progress.active()) throw new InterruptedIOException();
      ContentValues values = new ContentValues();
      values.put(DISPLAY_NAME, new File(path).getName());
      values.put(MIME_TYPE, PreviewProvider.mime(path));
      values.put(RELATIVE_PATH, directory(path));
      values.put(IS_PENDING, 1);
      Uri dest = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values);
      if (dest == null) throw new IOException("Cannot create download");
      boolean finished = false;
      try {
        try (OutputStream out = resolver.openOutputStream(dest, "w")) {
          if (out == null) throw new IOException("Cannot write download");
          byte[] buf = new byte[65536];
          for (int n; (n = input.read(buf)) != -1; ) {
            if (!progress.active()) throw new InterruptedIOException();
            out.write(buf, 0, n);
          }
        }
        values.clear();
        values.put(IS_PENDING, 0);
        if (resolver.update(dest, values, null, null) != 1)
          throw new IOException("Cannot publish download");
        finished = true;
        records.edit().putString(path, dest.toString()).apply();
        return true;
      } finally {
        if (!finished) resolver.delete(dest, null, null);
      }
    }
  }

  int remove(List<String> paths) throws IOException {
    checkDestination();
    int count = 0;
    for (String path : paths) {
      Uri uri = find(path);
      if (uri == null) continue;
      if (resolver.delete(uri, null, null) != 1) throw new IOException("Could not remove copy");
      records.edit().remove(path).apply();
      count++;
    }
    return count;
  }
}
