package net.syncthing.encrypted;

import android.app.job.*;
import android.content.*;
import android.os.Environment;
import java.util.*;
import org.json.JSONObject;

// Syncthing uses the same phone identity for every share. Serialize sessions with the browser.
public final class AutoSync extends JobService {
  static final int ID = 4101;
  private volatile JobParameters current;

  static void schedule(Context context) {
    JobScheduler jobs = context.getSystemService(JobScheduler.class);
    for (String id : SyncPlan.ids(context)) {
      SyncPlan p = SyncPlan.load(context, id);
      if (!p.automatic || !p.syncs()) continue;
      if (jobs.getPendingJob(ID) == null) {
        JobInfo job =
            new JobInfo.Builder(ID, new ComponentName(context, AutoSync.class))
                .setPeriodic(15 * 60 * 1000L)
                .setPersisted(true)
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                .build();
        if (jobs.schedule(job) != JobScheduler.RESULT_SUCCESS)
          throw new IllegalStateException("Android did not schedule sync");
      }
      return;
    }
    jobs.cancel(ID);
  }

  @Override
  public boolean onStartJob(JobParameters job) {
    if (Main.visible) return false;
    current = job;
    Main.io.execute(
        () -> {
          try {
            for (String id : SyncPlan.ids(this)) {
              if (!active(job)) break;
              SyncPlan p = SyncPlan.load(this, id);
              if (!p.automatic || !p.syncs()) continue;
              String state;
              if (!Environment.isExternalStorageManager()) state = "Allow file access to resume";
              else if (!p.allowed(this)) state = "Waiting for Wi-Fi";
              else state = runOne(p, job);
              getSharedPreferences(p.prefs(), 0)
                  .edit()
                  .putString("last", "Background · " + state)
                  .apply();
            }
          } finally {
            if (current == job) {
              current = null;
              jobFinished(job, false);
            }
          }
        });
    return true;
  }

  boolean active(JobParameters job) {
    return job == current && !Main.visible;
  }

  String runOne(SyncPlan p, JobParameters job) {
    Engine e = new Engine(getApplicationContext());
    try {
      if (!active(job)) return "Paused";
      p.validate(this);
      e.sync(p.root(), p);
      int quiet = 0;
      for (int i = 0; i < 150 && active(job); i++) {
        Thread.sleep(1000);
        if (!e.connected()) {
          quiet = 0;
          continue;
        }
        JSONObject remote =
            new JSONObject(e.get("db/completion?folder=" + p.id + "&device=" + e.profile.peer));
        if ("notSharing".equals(remote.optString("remoteState"))) return "Folder not shared";
        JSONObject info = new JSONObject(e.get("db/status?folder=" + p.id));
        if (!info.optString("error").isEmpty() || info.optInt("errors") > 0)
          return "Check folder errors";
        boolean idle =
            "valid".equals(remote.optString("remoteState"))
                && "idle".equals(info.optString("state"))
                && ("sendonly".equals(p.mode) || info.optInt("needTotalItems") == 0)
                && ("receiveonly".equals(p.mode) || remote.optInt("needItems") == 0);
        quiet = idle ? quiet + 1 : 0;
        if (quiet >= 8)
          return "Idle at " + android.text.format.DateFormat.getTimeFormat(this).format(new Date());
      }
      return "Will resume next run";
    } catch (Exception ex) {
      return "Check sync settings";
    } finally {
      try {
        e.stopEngine();
      } catch (Exception ignored) {
      }
    }
  }

  @Override
  public boolean onStopJob(JobParameters job) {
    current = null;
    return false;
  }
}
