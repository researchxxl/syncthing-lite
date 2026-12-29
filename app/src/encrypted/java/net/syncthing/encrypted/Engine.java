package net.syncthing.encrypted;

import static java.nio.charset.StandardCharsets.UTF_8;

import android.graphics.*;
import android.net.*;
import android.os.*;
import android.text.*;
import android.view.*;
import android.widget.*;
import java.io.*;
import java.nio.file.Files;
import java.util.*;
import java.util.concurrent.*;
import org.json.*;

final class Engine {
  final android.content.Context context;
  final File home, stage, runtime, outbox;
  volatile java.lang.Process engine;
  SyncPlan selected = new SyncPlan();
  ConnectivityManager.NetworkCallback watcher;

  void select(SyncPlan plan) throws Exception {
    stopEngine();
    selected = plan;
  }

  void checkNetwork() throws IOException {
    if (!selected.allowed(context))
      throw new IOException(selected.disabled() ? "Folder disabled" : "Waiting for Wi-Fi");
  }

  void watchWifi() {
    if (!selected.wifi) return;
    final java.lang.Process running = engine;
    final SyncPlan current = selected;
    watcher =
        new ConnectivityManager.NetworkCallback() {
          public void onLost(Network n) {
            running.destroy();
          }

          public void onCapabilitiesChanged(Network n, NetworkCapabilities c) {
            if (!current.allowed(context)) running.destroy();
          }
        };
    context.getSystemService(ConnectivityManager.class).registerDefaultNetworkCallback(watcher);
  }

  Profile profile;
  String key;
  boolean browsing;

  Engine(android.content.Context context) {
    this.context = context;
    home = context.getFilesDir();
    stage = new File(home, "stage");
    runtime = new File(home, "runtime");
    outbox = new File(home, "outbox");
  }

  void start(boolean upload) throws Exception {
    checkNetwork();
    if (upload && !selected.canUpload()) throw new IOException("Uploads disabled");
    if (engine != null && engine.isAlive() && !upload && browsing) return;
    stopEngine();
    File root = upload ? outbox : stage;
    new File(root, ".stfolder").mkdirs();
    Files.write(new File(root, ".stignore").toPath(), "*\n".getBytes(UTF_8));
    launch(
        root,
        upload ? new File(runtime, "database") : selected.data(home),
        upload ? "sendonly" : "receiveonly",
        false);
  }

  void sync(File root, SyncPlan plan) throws Exception {
    select(plan);
    checkNetwork();
    File db = new File(plan.data(home), "sync-index");
    plan.prepareRoot(root, db);
    launch(root, db, plan.mode, true);
  }

  void launch(File root, File database, String mode, boolean persistent) throws Exception {
    browsing = !persistent && mode.equals("receiveonly");
    profile = new Profile();
    try {
      profile.prepare(home, runtime, root, mode, persistent, selected);
    } catch (Exception e) {
      purge(runtime);
      throw e;
    }
    key = profile.api;
    ProcessBuilder b =
        new ProcessBuilder(
            context.getApplicationInfo().nativeLibraryDir + "/libsyncthingnative.so",
            "serve",
            "--config=" + runtime,
            "--data=" + database,
            "--log-level=WARN",
            "--no-browser",
            "--no-upgrade",
            "--no-restart");

    b.environment().put("HOME", home.toString());
    b.environment().put("STMONITORED", "1");
    b.environment().put("TMPDIR", context.getCacheDir().toString());
    b.redirectErrorStream(true).redirectOutput(new File(context.getCacheDir(), "engine.log"));
    checkNetwork();
    engine = b.start();
    watchWifi();
    for (int i = 0; i < 120; i++) {
      if (!engine.isAlive()) throw new IOException("Engine stopped");
      try {
        get("system/status");
        return;
      } catch (IOException e) {
        Thread.sleep(125);
      }
    }
    throw new IOException("Startup timeout");
  }

  void stopEngine() throws Exception {
    if (watcher != null) {
      context.getSystemService(ConnectivityManager.class).unregisterNetworkCallback(watcher);
      watcher = null;
    }
    if (engine != null) {
      engine.destroy();
      try {
        if (!engine.waitFor(3, TimeUnit.SECONDS)) engine.destroyForcibly().waitFor();
      } catch (Exception ignored) {
      }
      if (engine.isAlive()) throw new IOException("Engine busy");
      engine = null;
    }
    purge(runtime);
    purge(outbox);
    purge(stage);
  }

  void purge(File d) throws Exception {
    File[] entries = d.listFiles();
    if (entries == null) return;
    for (File f : entries) {
      if (d.equals(stage) && (f.getName().equals(".stfolder") || f.getName().equals(".stignore")))
        continue;
      if (!Files.isSymbolicLink(f.toPath()) && f.isDirectory()) purge(f);
      Files.deleteIfExists(f.toPath());
    }
  }

  String get(String path) throws IOException {
    return request(path, null);
  }

  String request(String path, String body) throws IOException {
    try (LocalSocket socket = new LocalSocket()) {
      socket.connect(
          new LocalSocketAddress(home + "/gui.sock", LocalSocketAddress.Namespace.FILESYSTEM));
      socket.setSoTimeout(8000);
      String msg =
          (body == null ? "GET" : "POST")
              + " /rest/"
              + path
              + " HTTP/1.0\r\nHost: localhost\r\nX-API-Key: "
              + key
              + "\r\nConnection: close\r\n";
      if (body != null)
        msg +=
            "Content-Type: application/json\r\nContent-Length: "
                + body.getBytes(UTF_8).length
                + "\r\n";
      socket.getOutputStream().write((msg + "\r\n" + (body == null ? "" : body)).getBytes(UTF_8));
      BufferedReader r = new BufferedReader(new InputStreamReader(socket.getInputStream(), UTF_8));
      String s = r.readLine();
      if (s == null || !s.contains(" 200 ")) throw new IOException("API failed " + s);
      while ((s = r.readLine()) != null && !s.isEmpty()) {}
      StringBuilder data = new StringBuilder();
      while ((s = r.readLine()) != null) data.append(s);
      return data.toString();
    }
  }

  // Encrypted index batches can contain a child before its parent. Syncthing
  // returns HTTP 500 from db/browse until the tree can be assembled.
  String browse(java.util.function.BooleanSupplier active, Runnable waiting) throws Exception {
    for (int attempt = 0; active.getAsBoolean(); attempt++) {
      try {
        return get("db/browse?folder=" + selected.id);
      } catch (IOException error) {
        if (attempt >= 90
            || !String.valueOf(error.getMessage()).startsWith("API failed HTTP/1.")
            || !error.getMessage().contains(" 500 ")) throw error;
        if (attempt == 0) waiting.run();
        Thread.sleep(1000);
      }
    }
    throw new InterruptedIOException();
  }

  void ignore(String path) throws Exception {
    JSONArray lines = new JSONArray();
    if (path != null) {
      lines.put(include(path));
    }
    lines.put("*");
    request("db/ignores?folder=" + selected.id, new JSONObject().put("ignore", lines).toString());
  }

  static String include(String path) {
    StringBuilder escaped = new StringBuilder("!/");
    for (char c : path.toCharArray()) {
      if ("*?[]{},".indexOf(c) >= 0) escaped.append('\\');
      escaped.append(c);
    }
    return escaped.toString();
  }

  interface Progress {
    boolean active();

    void update(String text);
  }

  boolean connected() throws Exception {
    return new JSONObject(get("system/connections"))
        .getJSONObject("connections")
        .getJSONObject(profile.peer)
        .optBoolean("connected");
  }

  boolean shared() throws Exception {
    return "valid"
        .equals(
            new JSONObject(get("db/completion?folder=" + selected.id + "&device=" + profile.peer))
                .optString("remoteState"));
  }

  static boolean valid(String name) {
    return !name.isEmpty()
        && !name.startsWith(".")
        && !name.contains("/")
        && !name.contains("\\")
        && !name.matches("(?s).*\\p{Cntrl}.*")
        && name.equals(name.trim());
  }

  static void walk(JSONArray arr, String prefix, List<String> rows, Map<String, Long> sizes)
      throws Exception {
    for (int i = 0; i < arr.length(); i++) {
      JSONObject o = arr.getJSONObject(i);
      String name = o.getString("name");
      if (!valid(name)) continue;
      String path = prefix + name;
      if (o.getString("type").endsWith("DIRECTORY")) {
        rows.add(path + "/");
        if (o.optJSONArray("children") != null)
          walk(o.getJSONArray("children"), path + "/", rows, sizes);
      } else if (o.getString("type").endsWith("_FILE")) {
        rows.add(path);
        sizes.put(path, o.optLong("size"));
      }
    }
  }

  File target(File root, String path) throws IOException {
    for (String part : path.split("/", -1)) if (!valid(part)) throw new IOException("Invalid path");
    File f = new File(root, path);
    if (!f.getCanonicalPath().equals(root.getCanonicalPath() + "/" + path))
      throw new IOException("Invalid path");
    return f;
  }

  void upload(String path, InputStream input, Progress progress) throws Exception {
    try {
      start(true);
      File f = target(outbox, path);
      String fileQuery = "db/file?folder=" + selected.id + "&file=" + Uri.encode(path);
      progress.update("Checking the server…");
      // Use a fresh send-only index, initially ignoring everything. Wait for the remote index.
      boolean ready = false;
      for (int i = 0; i < 300 && progress.active(); i++) {
        Thread.sleep(500);
        if (!connected()) continue;
        JSONObject completion =
            new JSONObject(get("db/completion?folder=" + selected.id + "&device=" + profile.peer));
        if ("valid".equals(completion.optString("remoteState"))
            && (completion.optLong("sequence") > 0
                || (i >= 12 && completion.optLong("globalItems") == 0))) {
          ready = true;
          break;
        }
      }
      if (!ready || !progress.active()) throw new IOException("No server index");
      try {
        JSONObject existing = new JSONObject(get(fileQuery));
        if (!existing.isNull("global") && !existing.getJSONObject("global").optBoolean("deleted"))
          throw new java.nio.file.FileAlreadyExistsException(path);
      } catch (IOException e) {
        if (!String.valueOf(e.getMessage()).contains(" 404 ")) throw e;
      }
      List<String> known = new ArrayList<>();
      walk(
          new JSONArray(
              browse(progress::active, () -> progress.update("Waiting for the folder index…"))),
          "",
          known,
          new HashMap<>());
      for (String item : known) {
        if (item.equalsIgnoreCase(path) || item.equalsIgnoreCase(path + "/"))
          throw new java.nio.file.FileAlreadyExistsException(path);
      }
      int slash = path.lastIndexOf('/');
      if (slash >= 0 && !known.contains(path.substring(0, slash + 1)))
        throw new IOException("Missing parent");
      progress.update("Preparing encrypted upload…");
      f.getParentFile().mkdirs();
      if (input == null) {
        if (!f.mkdir()) throw new IOException();
      } else {
        try (OutputStream out =
            Files.newOutputStream(f.toPath(), java.nio.file.StandardOpenOption.CREATE_NEW)) {
          byte[] buffer = new byte[65536];
          for (int n; progress.active() && (n = input.read(buffer)) != -1; )
            out.write(buffer, 0, n);
        }
      }
      if (!progress.active()) throw new InterruptedIOException();
      ignore(path);
      request("db/scan?folder=" + selected.id, "");
      progress.update("Waiting for the server to confirm…");
      for (int i = 0; i < 1800 && progress.active(); i++) {
        Thread.sleep(500);
        JSONObject info = new JSONObject(get(fileQuery));
        JSONObject local = info.optJSONObject("local");
        if (local == null
            || local.optBoolean("ignored")
            || local.optBoolean("invalid")
            || local.optBoolean("deleted")) continue;
        JSONArray sources = info.optJSONArray("availability");
        if (sources != null)
          for (int j = 0; j < sources.length(); j++) {
            JSONObject source = sources.getJSONObject(j);
            if (profile.peer.equals(source.optString("id"))
                && !source.optBoolean("fromTemporary")
                && local
                    .getJSONArray("version")
                    .toString()
                    .equals(info.getJSONObject("global").getJSONArray("version").toString()))
              return;
          }
      }
      throw new IOException("No acknowledgement");
    } finally {
      stopEngine();
    }
  }

  ParcelFileDescriptor download(String path, Progress progress) throws Exception {
    start(false);
    File f = target(stage, path);
    int retries = 0;
    // The selective pull may start before Syncthing has created ignored parents.
    Files.createDirectories(f.getParentFile().toPath());
    try {
      ignore(path);
      for (int i = 0; i < 1800 && progress.active(); i++) {
        if (f.isFile()) return ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY);
        if (i % 6 == 0) {
          JSONObject state = new JSONObject(get("db/status?folder=" + selected.id));
          long bytes = state.optLong("needBytes");
          if (i >= 12
              && bytes > 0
              && (state.optInt("errors") > 0 || state.optInt("pullErrors") > 0)) {
            if (retries++ >= 2) throw new IOException("Repeated download error");
            progress.update("Retrying the encrypted transfer…");
            stopEngine();
            if (!progress.active()) throw new InterruptedIOException();
            start(false);
            Files.createDirectories(f.getParentFile().toPath());
            ignore(path);
            Thread.sleep(1000);
            continue;
          }
          if (bytes > 0)
            progress.update(
                android.text.format.Formatter.formatFileSize(context, bytes) + " remaining");
        }
        Thread.sleep(500);
      }
      throw new IOException("Download timed out");
    } finally {
      try {
        ignore(null);
        purge(stage);
      } catch (Exception e) {
        stopEngine();
      }
    }
  }
}
