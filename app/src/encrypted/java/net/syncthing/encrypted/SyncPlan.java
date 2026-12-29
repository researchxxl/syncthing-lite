package net.syncthing.encrypted;

import static java.nio.charset.StandardCharsets.UTF_8;

import android.content.*;
import android.os.Environment;
import java.io.*;
import java.nio.file.*;
import java.util.*;

final class SyncPlan {
  static final String[] MODES = {
    "manual", "sendreceive", "receiveonly", "sendonly", "browse", "disabled"
  };
  static final String[] NAMES = {
    "On demand", "Bidirectional", "Download only", "Upload only", "Browse only", "Disabled"
  };
  static final String[] HELP = {
    "Browse and transfer individual files. No automatic copies.",
    "Changes and deletions travel both ways. Local edits can replace remote copies.",
    "Apply remote changes and deletions here. Local edits stay on this phone and may block"
        + " updates.",
    "Send phone changes and deletions. Remote edits stay on the server and can cause conflicts.",
    "Open or save remote files without sending changes or keeping a synced copy.",
    "Pause all transfers for this folder. Existing copies stay on your phone."
  };
  static final String ORIGINAL = "sample";
  final String id;
  String label, location, secret = "";
  boolean wifi, automatic;

  SyncPlan() {
    this(ORIGINAL);
  }

  SyncPlan(String id) {
    if (!id.matches("[A-Za-z0-9_-][A-Za-z0-9._-]{0,63}"))
      throw new IllegalArgumentException(
          "Use the exact folder ID, with letters, digits, dots, underscores or hyphens.");
    this.id = id;
    label = id.equals(ORIGINAL) ? "Sample" : id;
    location = "Documents/Syncthing/" + label;
  }

  boolean syncs() {
    return index() >= 1 && index() <= 3;
  }

  boolean canUpload() {
    return mode.equals("manual") || mode.equals("sendreceive") || mode.equals("sendonly");
  }

  boolean disabled() {
    return mode.equals("disabled");
  }

  boolean allowed(Context ctx) {
    if (disabled()) return false;
    if (!wifi) return true;
    android.net.ConnectivityManager cm =
        ctx.getSystemService(android.net.ConnectivityManager.class);
    android.net.NetworkCapabilities caps = cm.getNetworkCapabilities(cm.getActiveNetwork());
    return caps != null && caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI);
  }

  File data(File home) {
    return ORIGINAL.equals(id) ? home : new File(home, "shares/" + id);
  }

  String prefs() {
    return ORIGINAL.equals(id) ? "sync-plan" : "folder-" + id;
  }

  static SortedSet<String> ids(Context ctx) {
    SortedSet<String> result = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
    result.add(ORIGINAL);
    result.addAll(
        ctx.getSharedPreferences("dashboard", 0).getStringSet("ids", Collections.emptySet()));
    return result;
  }

  void validate(Context ctx) {
    if (label.trim().isEmpty() || !Engine.valid(label))
      throw new IllegalArgumentException("Choose a valid folder name.");
    if (!ORIGINAL.equals(id) && secret.isEmpty())
      throw new IllegalArgumentException("Enter the folder encryption password.");
    if (!location.contains("/")
        || location.equalsIgnoreCase("Android")
        || location.toLowerCase(Locale.ROOT).startsWith("android/"))
      throw new IllegalArgumentException("Use a subfolder such as Documents/Syncthing/Notes.");
    for (String part : location.split("/", -1))
      if (!Engine.valid(part))
        throw new IllegalArgumentException(
            "Use a relative path without hidden folders or outer spaces.");
    for (String other : ids(ctx)) {
      if (other.equals(id)) continue;
      if (other.equalsIgnoreCase(id))
        throw new IllegalArgumentException("Folder ID already in use.");
      String a = location.toLowerCase(Locale.ROOT) + "/",
          b = load(ctx, other).location.toLowerCase(Locale.ROOT) + "/";
      if (a.startsWith(b) || b.startsWith(a))
        throw new IllegalArgumentException("Choose a phone folder separate from " + other + ".");
    }
  }

  String mode = "manual";
  boolean all = false;
  final SortedSet<String> paths = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);

  int index() {
    return Arrays.asList(MODES).indexOf(mode);
  }

  String summary() {
    return NAMES[index()]
        + (!syncs() ? "" : "  ·  " + (all ? "Entire library" : paths.size() + " selected"));
  }

  File root() {
    return new File(Environment.getExternalStorageDirectory(), location);
  }

  static SyncPlan load(Context ctx) {
    return load(ctx, ORIGINAL);
  }

  static SyncPlan load(Context ctx, String id) {
    SyncPlan p = new SyncPlan(id);
    SharedPreferences prefs = ctx.getSharedPreferences(p.prefs(), 0);
    p.label = prefs.getString("label", p.label);
    p.location = prefs.getString("location", p.location);
    p.secret = prefs.getString("secret", "");
    p.wifi = prefs.getBoolean("wifi", false);
    p.automatic = prefs.getBoolean("auto", false);
    p.mode = prefs.getString("mode", "manual");
    p.all = prefs.getBoolean("all", false);
    p.paths.addAll(prefs.getStringSet("paths", Collections.emptySet()));
    return p;
  }

  void save(Context ctx) {
    validate(ctx);
    ctx.getSharedPreferences(prefs(), 0)
        .edit()
        .putString("label", label)
        .putString("location", location)
        .putString("secret", secret)
        .putBoolean("wifi", wifi)
        .putBoolean("auto", automatic && syncs())
        .putString("mode", mode)
        .putBoolean("all", all)
        .putStringSet("paths", new HashSet<>(paths))
        .apply();
    SortedSet<String> saved = ids(ctx);
    saved.add(id);
    ctx.getSharedPreferences("dashboard", 0)
        .edit()
        .putStringSet("ids", new HashSet<>(saved))
        .apply();
  }

  // A missing marker can mean storage was removed. Never rescan an empty replacement as deletions.
  void prepareRoot(File root, File db) throws IOException {
    if (!syncs() || (!all && paths.isEmpty()))
      throw new IOException("Choose files or folders first.");
    StringBuilder rules = new StringBuilder();
    if (!all) {
      for (String item : paths) {
        String path = item.endsWith("/") ? item.substring(0, item.length() - 1) : item;
        for (String part : path.split("/", -1))
          if (!Engine.valid(part)) throw new IOException("Invalid selection");
        rules.append(Engine.include(path)).append('\n');
      }
      rules.append("*\n");
    }
    File marker = new File(root, ".stfolder"),
        token = new File(marker, "phone-id"),
        identity = new File(db, "phone-id");
    if (!identity.exists()) {
      if (root.exists() && (!root.isDirectory() || root.list() == null || root.list().length != 0))
        throw new IOException("Move existing files out of " + location + " before first setup.");
      if (db.exists() || !db.mkdirs() || !marker.mkdirs())
        throw new IOException("Cannot create sync folder.");
      byte[] id = UUID.randomUUID().toString().getBytes(UTF_8);
      Files.write(token.toPath(), id, StandardOpenOption.CREATE_NEW);
      Files.write(identity.toPath(), id, StandardOpenOption.CREATE_NEW);
    }
    if (!token.isFile()
        || !Arrays.equals(
            Files.readAllBytes(token.toPath()), Files.readAllBytes(identity.toPath())))
      throw new IOException(
          "Sync folder missing or replaced. Restore its original .stfolder before syncing.");
    File tmp = File.createTempFile("ignore", ".tmp", marker);
    Files.write(tmp.toPath(), rules.toString().getBytes(UTF_8));
    if (!tmp.renameTo(new File(root, ".stignore")))
      throw new IOException("Cannot update the selection.");
  }
}
