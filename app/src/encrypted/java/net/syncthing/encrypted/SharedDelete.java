package net.syncthing.encrypted;

import android.net.Uri;
import java.io.*;
import java.nio.file.Files;
import java.util.*;
import org.json.*;

// Work only in a disposable replica. Its index has no history of other
// transfers. The regular sync root and phone downloads are never cleared.
final class SharedDelete {
  final String id, path, name;
  final Map<String, String> expected = new TreeMap<>();
  final Map<String, Long> disk = new TreeMap<>();
  long bytes;
  int files;
  boolean submitted;

  SharedDelete(String id, String path, String listing) throws Exception {
    this.id = id;
    this.path = path;
    name = path.endsWith("/") ? path.substring(0, path.length() - 1) : path;
    for (String part : name.split("/", -1))
      if (!Engine.valid(part)) throw new IOException("Invalid path");
    inspect(new JSONArray(listing), "");
    if (!expected.containsKey(path)) throw new IOException("Refresh the folder first.");
  }

  void inspect(JSONArray list, String prefix) throws Exception {
    for (int i = 0; i < list.length(); i++) {
      JSONObject entry = list.getJSONObject(i);
      String base = entry.getString("name"), file = prefix + base;
      String type = entry.getString("type");
      boolean folder = type.endsWith("_DIRECTORY");
      String key = folder ? file + "/" : file;
      if (key.equals(path) || (path.endsWith("/") && key.startsWith(path))) {
        if (!Engine.valid(base) || (!folder && !type.endsWith("_FILE")))
          throw new IOException(
              "Contains hidden or unsupported entries. Manage this folder on the PC.");
        long size = folder ? -1 : entry.getLong("size");
        if (!folder) {
          files++;
          bytes += size;
        }
        expected.put(key, size + "@" + entry.optString("modTime"));
        disk.put(file, size);
      }
      if (folder
          && entry.optJSONArray("children") != null
          && (path.startsWith(key) || key.startsWith(path)))
        inspect(entry.getJSONArray("children"), key);
    }
  }

  void verify(Engine e, Engine.Progress progress) throws Exception {
    SharedDelete fresh =
        new SharedDelete(
            id, path, e.browse(progress::active, () -> progress.update("Checking index…")));
    if (!expected.equals(fresh.expected))
      throw new IOException("Selection changed. Refresh and review it again.");
  }

  void snapshot(File f, String key, Map<String, Long> result) throws IOException {
    if (Files.isSymbolicLink(f.toPath())) throw new IOException("Unexpected link");
    if (f.isFile()) {
      result.put(key, f.length());
      return;
    }
    File[] children = f.listFiles();
    if (children == null) throw new IOException("Folder unavailable");
    result.put(key, -1L);
    for (File child : children) snapshot(child, key + "/" + child.getName(), result);
  }

  void permit(Engine e) throws IOException {
    if (!id.equals(e.selected.id)
        || !e.selected.canUpload()
        || !SyncPlan.load(e.context, id).canUpload())
      throw new IOException("This folder does not allow deletion.");
    e.checkNetwork();
  }

  void execute(Engine e, Engine.Progress progress) throws Exception {
    permit(e);
    if (!progress.active()) return;
    e.stopEngine();
    try {
      File target = e.target(e.outbox, name);
      if (!new File(e.outbox, ".stfolder").mkdirs())
        throw new IOException("Cannot create temporary folder.");
      Files.write(new File(e.outbox, ".stignore").toPath(), new byte[] {42, 10});
      progress.update("Checking the shared copy…");
      e.launch(e.outbox, new File(e.runtime, "delete-index"), "sendreceive", false);
      boolean ready = false;
      for (int i = 0; i < 300 && progress.active(); i++) {
        Thread.sleep(500);
        if (e.connected()
            && e.shared()
            && new JSONObject(e.get("db/status?folder=" + id)).optInt("globalFiles") >= files) {
          try {
            verify(e, progress);
            ready = true;
            break;
          } catch (IOException ex) {
            if (i > 20) throw ex;
          }
        }
      }
      if (!ready || !progress.active()) throw new IOException("Could not verify the server copy.");
      if (bytes > e.home.getUsableSpace()) throw new IOException("Not enough temporary space.");
      progress.update("Fetching the selected items for Syncthing to verify…");
      e.ignore(name);
      boolean pulled = false;
      for (int i = 0; i < 1800 && progress.active(); i++) {
        Thread.sleep(500);
        JSONObject status = new JSONObject(e.get("db/status?folder=" + id));
        if (!target.exists()
            || !"idle".equals(status.optString("state"))
            || status.optInt("needTotalItems") > 0
            || status.optInt("errors") > 0) continue;
        Map<String, Long> actual = new TreeMap<>();
        snapshot(target, name, actual);
        if (!actual.equals(disk)) continue;
        pulled = true;
        break;
      }
      if (!pulled || !e.connected() || !e.shared())
        throw new IOException("Couldn't verify all selected items.");
      verify(e, progress);
      for (String item : disk.keySet()) {
        JSONObject info =
            new JSONObject(e.get("db/file?folder=" + id + "&file=" + Uri.encode(item)));
        JSONObject local = info.getJSONObject("local");
        if (local.optBoolean("ignored")
            || local.optBoolean("invalid")
            || local.optBoolean("deleted")
            || !local
                .getJSONArray("version")
                .toString()
                .equals(info.getJSONObject("global").getJSONArray("version").toString()))
          throw new IOException("Version changed. Refresh and try again.");
      }
      verify(e, progress);
      Map<String, Long> finalTree = new TreeMap<>();
      snapshot(target, name, finalTree);
      if (!finalTree.equals(disk)) throw new IOException("Selection changed before deletion.");
      permit(e);
      if (!progress.active()) return;
      // Move precisely the confirmed subtree out of the replica in one operation.
      // Syncthing creates and sends the deletion records during this scan.
      if (!target.renameTo(new File(e.runtime, "removed")))
        throw new IOException("Could not move the temporary copy.");
      submitted = true;
      progress.update("Waiting for the server to confirm deletion…");
      e.request("db/scan?folder=" + id + "&sub=" + Uri.encode(name), "");
      Set<String> pending = new HashSet<>(disk.keySet());
      for (int i = 0; i < 240 && progress.active(); i++) {
        Thread.sleep(500);
        if (!e.connected() || !e.shared()) continue;
        for (Iterator<String> it = pending.iterator(); it.hasNext(); ) {
          JSONObject info =
              new JSONObject(e.get("db/file?folder=" + id + "&file=" + Uri.encode(it.next())));
          if (!info.getJSONObject("global").optBoolean("deleted")
              || !info.getJSONObject("local").optBoolean("deleted")) break;
          JSONArray av = info.optJSONArray("availability");
          if (av == null) break;
          boolean confirmed = false;
          for (int j = 0; j < av.length(); j++)
            if (e.profile.peer.equals(av.getJSONObject(j).optString("id"))) confirmed = true;
          if (!confirmed) break;
          it.remove();
        }
        if (pending.isEmpty()) return;
      }
      throw new IOException("Unconfirmed deletion");
    } finally {
      e.stopEngine();
    }
  }
}
