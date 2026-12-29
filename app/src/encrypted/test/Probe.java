package net.syncthing.encrypted;

import android.app.Instrumentation;
import android.os.*;
import java.io.*;
import java.util.*;
import org.json.*;

public class Probe extends Instrumentation implements Engine.Progress {
  public boolean active() {
    return true;
  }

  public void update(String msg) {
    android.util.Log.i("LiteProbe", msg);
  }

  public void onCreate(Bundle args) {
    start();
  }

  public void onStart() {
    Engine e = new Engine(getTargetContext());
    Bundle result = new Bundle();
    try {
      e.start(false);
      String json = "";
      for (int i = 0; i < 60; i++) {
        json = e.get("db/browse?folder=sample");
        if (json.contains("One [test]") && json.contains("Note.txt")) break;
        Thread.sleep(500);
      }
      update(json.substring(0, Math.min(400, json.length())));
      ArrayList<String> paths = new ArrayList<>();
      Engine.walk(new JSONArray(json), "", paths, new HashMap<>());
      if (!paths.contains("Notes/One [test].pdf")) throw new Exception("Missing fixture");
      try (InputStream stream =
          new ParcelFileDescriptor.AutoCloseInputStream(e.download("Notes/One [test].pdf", this))) {
        if (stream.read() != '%') throw new Exception("Bad PDF");
      }
      update("Download passed");
      Downloads copies = new Downloads(getTargetContext(), "sample");
      String sample = "Notes/One [test].pdf";
      if (!copies.save(e, sample, this) || copies.save(e, sample, this))
        throw new Exception("Duplicate handling");
      List<String> targets = Main.targets("Notes/", paths);
      if (targets.size() != 2 || !targets.contains("Notes/Inner/Note.txt"))
        throw new Exception("Folder selection");
      for (String target : targets) copies.save(e, target, this);
      if (copies.copies("Notes/").size() != 2 || copies.find(sample) == null)
        throw new Exception("Copy missing");
      if (copies.remove(copies.copies("Notes/")) != 2 || copies.find(sample) != null)
        throw new Exception("Local removal failed");
      if (!e.get("db/browse?folder=sample").contains("One [test]"))
        throw new Exception("Server changed");
      update("Phone downloads passed");
      String dir = "Folder " + System.currentTimeMillis();
      e.upload(dir, null, this);
      update("Directory passed");
      byte[] data = new byte[310000];
      new Random(55).nextBytes(data);
      String name = dir + "/Example [1].bin";
      e.upload(name, new ByteArrayInputStream(data), this);
      update("File passed");
      try {
        e.upload(name, new ByteArrayInputStream(data), this);
        throw new Exception("Overwrite allowed");
      } catch (java.nio.file.FileAlreadyExistsException expected) {
      }
      try (InputStream stream =
          new ParcelFileDescriptor.AutoCloseInputStream(e.download(name, this))) {
        for (byte b : data) if (stream.read() != (b & 255)) throw new Exception("Mismatch");
        if (stream.read() != -1) throw new Exception("Extra data");
      }
      File root = new File(getTargetContext().getExternalFilesDir(null), "Sync");
      SyncPlan plan = new SyncPlan();
      plan.mode = "receiveonly";
      plan.paths.add("Notes/");
      plan.save(getTargetContext());
      e.sync(root, SyncPlan.load(getTargetContext()));
      File selected = new File(root, "Notes/One [test].pdf");
      await(() -> selected.isFile(), "Missing selected download");
      if (new File(root, name).exists()) throw new Exception("Unselected file downloaded");
      e.stopEngine();
      File local = new File(root, "Notes/local.txt");
      java.nio.file.Files.write(local.toPath(), new byte[] {3, 1, 4});
      e.sync(root, plan);
      await(() -> e.connected() && e.shared(), "Receive only connection");
      Thread.sleep(2500);
      if (hasRemote(e, "Notes/local.txt")) throw new Exception("Local file escaped receive only");
      update("Download only passed");
      e.stopEngine();
      plan.mode = "sendonly";
      plan.all = true;
      File sent = new File(root, "sent.txt");
      java.nio.file.Files.write(sent.toPath(), new byte[] {4, 2});
      e.sync(root, plan);
      await(() -> hasRemote(e, "sent.txt"), "Send only acknowledgement");
      if (new File(root, name).exists()) throw new Exception("Upload only pulled file");
      update("Upload only passed");
      e.stopEngine();
      plan.mode = "sendreceive";
      File both = new File(root, "both.txt");
      java.nio.file.Files.write(both.toPath(), new byte[] {7, 8});
      e.sync(root, plan);
      await(
          () -> hasRemote(e, "both.txt") && new File(root, name).length() == data.length,
          "Two way transfer");
      update("Bidirectional passed");
      e.stopEngine();
      plan.all = false;
      plan.paths.clear();
      plan.paths.add("Notes/One [test].pdf");
      e.sync(root, plan);
      await(() -> e.connected() && e.shared(), "Selection change");
      Thread.sleep(2000);
      if (!sent.exists() || !both.exists()) throw new Exception("Deselection deleted files");
      e.stopEngine();
      if (!new File(root, ".stfolder").renameTo(new File(root, "marker"))) throw new Exception();
      try {
        e.sync(root, plan);
        throw new Exception("Missing marker accepted");
      } catch (IOException expected) {
      }
      SyncPlan archive = new SyncPlan("archive-02");
      archive.label = "Archive";
      archive.secret = Profile.seal(e.home, archive.id, "another-fixture-password");
      archive.mode = "browse";
      archive.save(getTargetContext());
      archive = SyncPlan.load(getTargetContext(), archive.id);
      if (!SyncPlan.load(getTargetContext()).mode.equals("receiveonly")
          || SyncPlan.ids(getTargetContext()).size() != 2) throw new Exception("Settings leaked");
      e.select(archive);
      e.start(false);
      await(() -> e.get("db/browse?folder=archive-02").contains("sample.txt"), "Missing Archive");
      if (e.get("db/browse?folder=archive-02").contains("One [test]"))
        throw new Exception("Cross-folder index");
      try (InputStream in =
          new ParcelFileDescriptor.AutoCloseInputStream(e.download("sample.txt", this))) {
        if (in.read() != 's') throw new Exception("Wrong content");
      }
      try {
        e.upload("blocked", new ByteArrayInputStream(data), this);
        throw new Exception("Browse-only upload");
      } catch (IOException expected) {
      }
      archive.mode = "receiveonly";
      archive.all = true;
      File other = new File(getTargetContext().getExternalFilesDir(null), "Archive");
      e.sync(other, archive);
      await(() -> new File(other, "sample.txt").isFile(), "Second folder sync");
      if (new File(other, "Notes").exists() || new File(root, "sample.txt").exists())
        throw new Exception("Cross-folder file");
      e.stopEngine();
      archive.mode = "disabled";
      e.select(archive);
      try {
        e.start(false);
        throw new Exception("Disabled started");
      } catch (IOException expected) {
      }
      archive.location = "Documents/Syncthing/Sample/Nested";
      try {
        archive.save(getTargetContext());
        throw new Exception("Overlap accepted");
      } catch (IllegalArgumentException expected) {
      }
      e.select(SyncPlan.load(getTargetContext()));
      e.start(false);
      await(() -> e.get("db/browse?folder=sample").contains("One [test]"), "Original missing");
      if (e.get("db/browse?folder=sample").contains("sample.txt"))
        throw new Exception("Original changed");
      update("Independent folders passed");
      try {
        new SharedDelete("sample", "Notes/", json.replace("Note.txt", ".hidden"));
        throw new Exception("Hidden content allowed");
      } catch (IOException expected) {
      }
      try {
        new SharedDelete("sample", "/", json);
        throw new Exception("Root selection allowed");
      } catch (IOException expected) {
      }
      SharedDelete deletion =
          new SharedDelete("sample", dir + "/", e.get("db/browse?folder=sample"));
      try {
        deletion.execute(e, this);
        throw new Exception("Read-only delete allowed");
      } catch (IOException expected) {
      }
      SyncPlan writable = new SyncPlan();
      writable.save(getTargetContext());
      e.select(writable);
      deletion.execute(e, this);
      update("Shared folder deletion passed");
      e.start(false);
      await(
          () ->
              e.connected()
                  && e.shared()
                  && e.get("db/browse?folder=sample").contains("both.txt"),
          "Missing sibling");
      new SharedDelete("sample", "both.txt", e.get("db/browse?folder=sample")).execute(e, this);
      update("Shared file deletion passed");
      e.start(false);
      await(
          () ->
              e.connected()
                  && e.shared()
                  && !e.get("db/browse?folder=sample").contains("both.txt")
                  && !e.get("db/browse?folder=sample").contains(dir)
                  && e.get("db/browse?folder=sample").contains("sent.txt"),
          "Wrong deletion");
      plan.mode = "receiveonly";
      plan.save(getTargetContext());
      if (!new Profile().localID(e.home).equals(e.profile.device)) throw new Exception("Wrong ID");
      e.stopEngine();
      SyncPlan stored = SyncPlan.load(getTargetContext(), "archive-02");
      stored.mode = "receiveonly";
      stored.all = true;
      stored.automatic = true;
      stored.wifi = true;
      stored.save(getTargetContext());
      AutoSync.schedule(getTargetContext());
      android.app.job.JobScheduler scheduler =
          getTargetContext().getSystemService(android.app.job.JobScheduler.class);
      if (scheduler.getPendingJob(AutoSync.ID) == null
          || !SyncPlan.load(getTargetContext(), stored.id).wifi) throw new Exception("Job missing");
      stored.mode = "disabled";
      stored.save(getTargetContext());
      AutoSync.schedule(getTargetContext());
      if (scheduler.getPendingJob(AutoSync.ID) != null) throw new Exception("Job not cancelled");
      update("Scheduling passed");
      Main main =
          (Main)
              startActivitySync(
                  new android.content.Intent(getTargetContext(), Main.class)
                      .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK));
      runOnMainSync(
          () -> {
            main.dashboard();
            java.util.ArrayList<android.view.View> labels = new java.util.ArrayList<>();
            main.base.findViewsWithText(labels, "Archive", android.view.View.FIND_VIEWS_WITH_TEXT);
            if (labels.isEmpty()) throw new AssertionError("No Archive card");
            labels.clear();
            main.base.findViewsWithText(labels, "Browse", android.view.View.FIND_VIEWS_WITH_TEXT);
            if (labels.size() != 1) throw new AssertionError("Disabled browse");
            labels.get(0).performClick();
            if (!"sample".equals(main.active)) throw new AssertionError("Incorrect active ID");
            labels.clear();
            main.base.findViewsWithText(
                labels,
                "Upload file or create folder",
                android.view.View.FIND_VIEWS_WITH_CONTENT_DESCRIPTION);
            if (!labels.isEmpty()) throw new AssertionError("Read-only +");
            main.titles = new ArrayList<>(paths);
            android.app.AlertDialog menu = main.itemMenu("Notes/");
            if (menu.getListView().getAdapter().getCount() != 1
                || !menu.getListView().getAdapter().getItem(0).equals("Download"))
              throw new AssertionError("Download action");
            menu.dismiss();
            menu = main.itemMenu(sample);
            if (!menu.getListView().getAdapter().getItem(1).equals("Save as…"))
              throw new AssertionError("Save as action");
            menu.dismiss();
            SyncPlan manual = SyncPlan.load(main);
            manual.mode = "manual";
            manual.save(main);
            main.library();
            main.base.findViewsWithText(
                labels,
                "Upload file or create folder",
                android.view.View.FIND_VIEWS_WITH_CONTENT_DESCRIPTION);
            if (labels.size() != 1) throw new AssertionError("Missing +");
            menu = main.itemMenu(sample);
            if (!menu.getListView().getAdapter().getItem(2).equals("Delete from shared folder…"))
              throw new AssertionError("Missing shared deletion");
            menu.dismiss();
            update("Action menus passed");
            main.onBackPressed();
            if (main.active != null) throw new AssertionError("No return to dashboard");
            main.finish();
          });
      update("Dashboard passed");
      result.putString("result", "PASS");
    } catch (Throwable t) {
      result.putString("error", android.util.Log.getStackTraceString(t));
    } finally {
      try {
        e.stopEngine();
      } catch (Exception ex) {
        result.putString("cleanup", "failed");
      }
    }
    finish(0, result);
  }

  interface Condition {
    boolean check() throws Exception;
  }

  void await(Condition c, String message) throws Exception {
    for (int i = 0; i < 80; i++) {
      if (c.check()) return;
      Thread.sleep(500);
    }
    throw new Exception(message);
  }

  boolean hasRemote(Engine e, String path) throws Exception {
    try {
      JSONArray rows =
          new JSONObject(e.get("db/file?folder=sample&file=" + android.net.Uri.encode(path)))
              .optJSONArray("availability");
      if (rows != null)
        for (int i = 0; i < rows.length(); i++)
          if (e.profile.peer.equals(rows.getJSONObject(i).optString("id"))) return true;
    } catch (IOException ex) {
      if (!ex.getMessage().contains("404")) throw ex;
    }
    return false;
  }
}
