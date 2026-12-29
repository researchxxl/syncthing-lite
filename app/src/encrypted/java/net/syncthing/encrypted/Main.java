package net.syncthing.encrypted;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.graphics.*;
import android.graphics.drawable.GradientDrawable;
import android.graphics.pdf.PdfRenderer;
import android.net.*;
import android.os.*;
import android.text.*;
import android.view.*;
import android.widget.*;
import java.io.*;
import java.util.*;
import java.util.concurrent.*;
import net.syncthing.lite.R;
import net.syncthing.lite.adapters.FileRow;
import org.json.*;

public class Main extends Activity {
  static final ExecutorService io = Executors.newSingleThreadExecutor();
  static Engine client;
  static volatile boolean visible;
  String active;
  String indexSnapshot = "[]";
  static final int INK = 0xff162f32, TEAL = 0xff09675b, BG = 0xfff4f6f1;
  String folder = "", saving, deviceId;
  Runnable pending;
  Map<String, Long> sizes = new HashMap<>();
  TextView crumb;
  EditText search;
  LinearLayout base;
  TextView status;
  ListView list;
  String query = "";
  volatile int generation;
  boolean preview;
  PdfRenderer pdf;
  int page;
  Bitmap bitmap;
  ArrayList<String> titles = new ArrayList<>(), shown = new ArrayList<>();

  int dp(int n) {
    return Math.round(n * getResources().getDisplayMetrics().density);
  }

  TextView label(String s, int size, int color) {
    TextView v = new TextView(this);
    v.setText(s);
    v.setTextSize(size);
    v.setTextColor(color);
    if (size >= 20) v.setTypeface(Typeface.DEFAULT_BOLD);
    return v;
  }

  void add(View v) {
    base.addView(v, new LinearLayout.LayoutParams(-1, -2));
  }

  void fill(View v) {
    base.addView(v, new LinearLayout.LayoutParams(-1, 0, 1));
  }

  TextView button(String s, Runnable r) {
    TextView b = label(s, 15, Color.WHITE);
    b.setGravity(Gravity.CENTER);
    b.setPadding(dp(14), dp(12), dp(14), dp(12));
    GradientDrawable d = new GradientDrawable();
    d.setCornerRadius(dp(14));
    d.setColor(TEAL);
    b.setBackground(d);
    b.setOnClickListener(v -> r.run());
    return b;
  }

  @Override
  public void onCreate(Bundle b) {
    super.onCreate(b);
    if (client == null) client = new Engine(getApplicationContext());
    if (b != null) {
      folder = b.getString("folder", "");
      saving = b.getString("saving");
      active = b.getString("active");
    }
    getWindow().setStatusBarColor(BG);
    getWindow().setNavigationBarColor(BG);
    getWindow().getDecorView().setSystemUiVisibility(8208);
    base = new LinearLayout(this);
    base.setOrientation(1);
    base.setBackgroundColor(BG);
    base.setPadding(dp(18), dp(16), dp(18), dp(12));
    setContentView(base);
  }

  @Override
  public void onStart() {
    super.onStart();
    visible = true;
    io.execute(
        () -> {
          try {
            client.purge(new File(getCacheDir(), "preview"));
          } catch (Exception ignored) {
          }
        });
    if (active == null) dashboard();
    else library();
  }

  @Override
  public void onResume() {
    super.onResume();
    if (pending != null) {
      Runnable action = pending;
      pending = null;
      action.run();
    }
  }

  @Override
  public void onSaveInstanceState(Bundle state) {
    super.onSaveInstanceState(state);
    state.putString("active", active);
    state.putString("folder", folder);
    state.putString("saving", saving);
  }

  @Override
  public void onStop() {
    visible = false;
    generation++;
    release();
    io.execute(
        () -> {
          try {
            client.stopEngine();
          } catch (Exception ignored) {
          }
        });
    super.onStop();
  }

  void navigate(String path) {
    folder = path;
    search.setText("");
    filter();
  }

  void up() {
    if (!query.isEmpty()) search.setText("");
    else if (!folder.isEmpty())
      navigate(folder.substring(0, folder.lastIndexOf('/', folder.length() - 2) + 1));
  }

  @Override
  public void onBackPressed() {
    if (preview) library();
    else if (!folder.isEmpty() || !query.isEmpty()) up();
    else if (active != null) dashboard();
    else super.onBackPressed();
  }

  void release() {
    if (pdf != null) pdf.close();
    pdf = null;
    bitmap = null;
  }

  void dashboard() {
    ++generation;
    active = null;
    indexSnapshot = "[]";
    preview = false;
    release();
    getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
    folder = query = "";
    saving = null;
    titles = new ArrayList<>();
    sizes = new HashMap<>();
    base.removeAllViews();
    io.execute(
        () -> {
          try {
            client.stopEngine();
          } catch (Exception ignored) {
          }
        });
    LinearLayout header = new LinearLayout(this);
    header.setGravity(Gravity.CENTER_VERTICAL);
    header.addView(label("Syncthing", 30, INK), new LinearLayout.LayoutParams(0, -2, 1));
    header.addView(button("+  Add folder", () -> edit(null)));
    add(header);
    TextView sub = label("Server   /   Encrypted folders", 15, TEAL);
    sub.setPadding(0, dp(12), 0, dp(22));
    add(sub);
    ScrollView scroll = new ScrollView(this);
    LinearLayout cards = new LinearLayout(this);
    cards.setOrientation(LinearLayout.VERTICAL);
    scroll.addView(cards);
    fill(scroll);
    for (String id : SyncPlan.ids(this)) {
      SyncPlan p = SyncPlan.load(this, id);
      LinearLayout card = new LinearLayout(this);
      card.setOrientation(LinearLayout.VERTICAL);
      GradientDrawable bg = new GradientDrawable();
      bg.setColor(Color.WHITE);
      bg.setCornerRadius(dp(18));
      card.setBackground(bg);
      card.setPadding(dp(16), dp(16), dp(16), dp(16));
      card.addView(label(p.label, 22, INK));
      TextView detail = label(id + "  ·  " + (p.wifi ? "Wi-Fi only" : "Any network"), 13, TEAL);
      detail.setPadding(0, dp(4), 0, dp(12));
      card.addView(detail);
      card.addView(label(p.summary(), 17, INK));
      if (p.syncs()) {
        card.addView(
            label((p.automatic ? "Automatic" : "Manual") + "  ·  " + p.location, 13, TEAL));
      }
      String state = getSharedPreferences(p.prefs(), 0).getString("last", "");
      if (!state.isEmpty() && !p.disabled()) card.addView(label(state, 13, TEAL));
      LinearLayout actions = new LinearLayout(this);
      actions.setPadding(0, dp(14), 0, 0);
      if (!p.disabled()) {
        actions.addView(
            button(
                "Browse",
                () -> {
                  active = id;
                  library();
                }),
            new LinearLayout.LayoutParams(0, -2, 1));
        actions.addView(new View(this), dp(6), 1);
      }
      actions.addView(
          button("Sync settings", () -> settings(SyncPlan.load(this, id))),
          new LinearLayout.LayoutParams(0, -2, 1.35f));
      TextView edit = label("Edit", 15, TEAL);
      edit.setPadding(dp(14), dp(10), 0, dp(10));
      edit.setOnClickListener(v -> edit(p));
      actions.addView(edit);
      actions.setGravity(Gravity.CENTER_VERTICAL);
      card.addView(actions);
      if (p.syncs()) {
        card.addView(new View(this), 1, dp(8));
        card.addView(button("Sync now", () -> confirmSync(p)));
      }
      cards.addView(card);
      cards.addView(new View(this), 1, dp(14));
    }
    TextView help =
        label(
            "Share each folder with this phone on the server. Keep the server in Receive Encrypted"
                + " mode.",
            14,
            TEAL);
    help.setPadding(0, dp(12), 0, dp(10));
    add(help);
    add(
        button(
            "Show phone device ID",
            () -> {
              try {
                deviceId = new Profile().localID(getFilesDir());
                deviceInfo();
              } catch (Exception ex) {
                Toast.makeText(this, "Device identity unavailable", Toast.LENGTH_SHORT).show();
              }
            }));
  }

  EditText field(LinearLayout parent, String hint, String value) {
    parent.addView(label(hint, 14, TEAL));
    EditText input = new EditText(this);
    input.setSingleLine();
    input.setText(value);
    input.setTextSize(16);
    parent.addView(input);
    return input;
  }

  void edit(SyncPlan existing) {
    LinearLayout form = new LinearLayout(this);
    form.setOrientation(LinearLayout.VERTICAL);
    form.setPadding(dp(22), dp(10), dp(22), dp(8));
    ScrollView scroll = new ScrollView(this);
    scroll.addView(form);
    boolean adding = existing == null;
    EditText id = field(form, "Syncthing folder ID", adding ? "" : existing.id);
    id.setEnabled(adding);
    EditText name = field(form, "Display name", adding ? "" : existing.label);
    EditText path =
        field(form, "Phone folder within internal storage", adding ? "" : existing.location);
    path.setHint("Documents/Syncthing/<folder ID>");
    EditText password =
        field(
            form, adding ? "Folder encryption password" : "New password · leave blank to keep", "");
    password.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
    password.setSaveEnabled(false);
    form.addView(
        label(
            "Use the exact ID and encryption password from the trusted device. New folders start in"
                + " Browse only. Choose a separate, empty phone directory for sync.",
            14,
            TEAL));
    AlertDialog dialog =
        new AlertDialog.Builder(this)
            .setTitle(adding ? "Add shared folder" : "Edit folder")
            .setView(scroll)
            .setNegativeButton("Cancel", null)
            .setPositiveButton(adding ? "Add" : "Save", null)
            .show();
    dialog
        .getButton(-1)
        .setOnClickListener(
            v -> {
              try {
                String code = id.getText().toString().trim();
                if (adding && SyncPlan.ids(this).contains(code))
                  throw new IllegalArgumentException("This ID is already on the dashboard.");
                SyncPlan p = adding ? new SyncPlan(code) : SyncPlan.load(this, code);
                if (adding) p.mode = "browse";
                p.label = name.getText().toString().trim();
                if (p.label.isEmpty()) p.label = code;
                String location = path.getText().toString().trim();
                if (!location.isEmpty()) p.location = location;
                if (!adding
                    && !p.location.equals(existing.location)
                    && new File(p.data(getFilesDir()), "sync-index/phone-id").exists()) {
                  throw new IllegalArgumentException(
                      "This phone directory is already paired. Keep the original path to prevent"
                          + " accidental deletions.");
                }
                if (password.length() > 0) {
                  p.secret = Profile.seal(getFilesDir(), code, password.getText().toString());
                  p.automatic = false;
                }
                p.save(this);
                AutoSync.schedule(this);
                password.setText("");
                dialog.dismiss();
                dashboard();
              } catch (Exception ex) {
                Toast.makeText(
                        this,
                        ex instanceof IllegalArgumentException
                            ? ex.getMessage()
                            : "Could not protect the password",
                        Toast.LENGTH_LONG)
                    .show();
              }
            });
  }

  void library() {
    if (active == null) {
      dashboard();
      return;
    }
    SyncPlan plan = SyncPlan.load(this, active);
    if (plan.disabled()) {
      dashboard();
      return;
    }
    int g = ++generation;
    getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
    preview = false;
    release();
    base.removeAllViews();
    LinearLayout header = new LinearLayout(this);
    header.setGravity(Gravity.CENTER_VERTICAL);
    TextView back = label("‹  " + plan.label, 24, INK);
    back.setOnClickListener(v -> dashboard());
    back.setMaxLines(2);
    header.addView(back, new LinearLayout.LayoutParams(0, -2, 1));
    header.addView(button("Refresh", this::library));
    add(header);
    status = label("Connecting to encrypted library…", 14, TEAL);
    status.setPadding(0, dp(8), 0, dp(14));
    add(status);
    status.setOnClickListener(v -> deviceInfo());

    LinearLayout options = new LinearLayout(this);
    options.setPadding(0, 0, 0, dp(12));
    options.addView(
        button("Sync settings\n" + plan.summary(), () -> settings(SyncPlan.load(this, active))),
        new LinearLayout.LayoutParams(0, -2, 1));
    if (plan.syncs()) {
      options.addView(new View(this), dp(8), 1);
      options.addView(
          button("Sync now", () -> confirmSync(plan)), new LinearLayout.LayoutParams(-2, -1));
    }
    add(options);
    search = new EditText(this);
    search.setSingleLine();
    search.setTextSize(16);
    search.setTextColor(INK);
    search.setHint("Search all files and folders");
    search.setHintTextColor(0xff5b7775);
    search.setText(query);
    GradientDrawable bg = new GradientDrawable();
    bg.setColor(Color.WHITE);
    bg.setCornerRadius(dp(14));
    search.setBackground(bg);
    search.setPadding(dp(14), dp(14), dp(14), dp(14));
    add(search);
    crumb = label("", 16, TEAL);
    crumb.setPadding(0, dp(14), 0, dp(12));
    crumb.setOnClickListener(v -> up());
    add(crumb);
    list = new ListView(this);
    list.setDividerHeight(1);
    fill(list);
    search.addTextChangedListener(
        new TextWatcher() {
          public void beforeTextChanged(CharSequence s, int a, int b, int c) {}

          public void onTextChanged(CharSequence s, int a, int b, int c) {}

          public void afterTextChanged(Editable s) {
            query = s.toString();
            filter();
          }
        });
    list.setOnItemClickListener(
        (p, v, i, id) -> {
          String path = shown.get(i);
          if (path.endsWith("/")) navigate(path);
          else open(path, null);
        });
    list.setOnItemLongClickListener(
        (parent, view, i, id) -> {
          itemMenu(shown.get(i));
          return true;
        });
    filter();
    LinearLayout footer = new LinearLayout(this);
    footer.setGravity(Gravity.CENTER_VERTICAL);
    footer.setPadding(0, dp(10), 0, 0);
    footer.addView(
        label("Hold a file or folder for options", 14, TEAL),
        new LinearLayout.LayoutParams(0, -2, 1));
    if (plan.canUpload()) {
      TextView plus = button("+", this::addMenu);
      plus.setTextSize(24);
      plus.setPadding(0, 0, 0, 0);
      plus.setContentDescription("Upload file or create folder");
      footer.addView(plus, dp(52), dp(52));
    }
    add(footer);
    io.execute(
        () -> {
          try {
            client.select(plan);
            if (g != generation) return;
            if (!plan.allowed(this)) {
              ui(g, () -> status.setText("Waiting for Wi-Fi · Refresh to retry"));
              return;
            }
            client.start(false);
            if (g != generation) return;
            String id = client.profile.device;
            ui(g, () -> deviceId = id);
            String prior = "";
            for (int i = 0; g == generation; i++) {
              String data =
                  client.browse(
                      () -> g == generation,
                      () -> ui(g, () -> status.setText("Receiving the folder index…")));
              if (!data.equals(prior)) {
                ArrayList<String> rows = new ArrayList<>();
                Map<String, Long> lengths = new HashMap<>();
                Engine.walk(new JSONArray(data), "", rows, lengths);
                rows.sort(String.CASE_INSENSITIVE_ORDER);
                ui(
                    g,
                    () -> {
                      getSharedPreferences(plan.prefs(), 0)
                          .edit()
                          .putStringSet("listing", new HashSet<>(rows))
                          .apply();
                      indexSnapshot = data;
                      titles = rows;
                      sizes = lengths;
                      filter();
                    });
                prior = data;
              }
              boolean ok = client.connected();
              String remote =
                  ok
                      ? new JSONObject(
                              client.get(
                                  "db/completion?folder="
                                      + plan.id
                                      + "&device="
                                      + client.profile.peer))
                          .optString("remoteState")
                      : "";
              boolean shared = "valid".equals(remote);
              String state =
                  shared
                      ? "Connected"
                      : ok
                          ? ("notSharing".equals(remote)
                              ? "the server hasn’t shared this folder"
                              : "Waiting for share · Tap for ID")
                          : i < 10 ? "Connecting…" : "Offline · Tap for device ID";
              ui(
                  g,
                  () -> {
                    status.setText(state + "  ·  " + sizes.size() + " files");
                    if (shared || "notSharing".equals(remote))
                      getSharedPreferences(plan.prefs(), 0)
                          .edit()
                          .putString(
                              "last",
                              shared
                                  ? "Last check  ·  " + sizes.size() + " files"
                                  : "Last check  ·  Folder not shared")
                          .apply();
                  });
              for (int t = 0; t < (i < 8 ? 10 : 60) && g == generation; t++) Thread.sleep(100);
            }
          } catch (Exception e) {
            error(g, e);
          }
        });
  }

  void settings(SyncPlan plan) {
    LinearLayout body = new LinearLayout(this);
    body.setOrientation(LinearLayout.VERTICAL);
    body.setPadding(dp(20), dp(8), dp(20), dp(8));
    ScrollView scroll = new ScrollView(this);
    scroll.addView(body);
    RadioGroup modes = new RadioGroup(this);
    for (int i = 0; i < SyncPlan.NAMES.length; i++) {
      RadioButton b = new RadioButton(this);
      b.setText(SyncPlan.NAMES[i]);
      b.setTextSize(16);
      b.setId(100 + i);
      modes.addView(b);
    }
    modes.check(100 + plan.index());
    body.addView(modes);
    CheckBox wifi = new CheckBox(this);
    wifi.setText("Wi-Fi only");
    wifi.setChecked(plan.wifi);
    body.addView(wifi);
    CheckBox automatic = new CheckBox(this);
    automatic.setText("Automatic background sync");
    automatic.setChecked(plan.automatic);
    body.addView(automatic);
    TextView help = label("", 14, INK);
    help.setPadding(0, dp(8), 0, dp(12));
    body.addView(help);
    CheckBox all = new CheckBox(this);
    all.setText("Entire folder");
    all.setChecked(plan.all);
    body.addView(all);
    TextView choose = button("", () -> {});
    body.addView(choose);
    TextView location =
        label(
            "Phone folder\n"
                + plan.location
                + "\n\n"
                + "Manual sync runs while open. Android schedules automatic sync roughly every 15"
                + " minutes or later. Unselected copies stay on your phone.",
            14,
            TEAL);
    location.setPadding(0, dp(12), 0, dp(4));
    body.addView(location);
    Runnable update =
        () -> {
          boolean manual = !plan.syncs();
          help.setText(SyncPlan.HELP[plan.index()]);
          automatic.setVisibility(manual ? View.GONE : View.VISIBLE);
          all.setVisibility(manual ? View.GONE : View.VISIBLE);
          choose.setVisibility(manual || plan.all ? View.GONE : View.VISIBLE);
          choose.setText("Choose files and folders  ·  " + plan.paths.size());
          location.setVisibility(manual ? View.GONE : View.VISIBLE);
        };
    choose.setOnClickListener(v -> choosePaths(plan, update));
    all.setOnCheckedChangeListener(
        (b, on) -> {
          plan.all = on;
          update.run();
        });
    modes.setOnCheckedChangeListener(
        (group, id) -> {
          plan.mode = SyncPlan.MODES[id - 100];
          update.run();
        });
    update.run();
    AlertDialog d =
        new AlertDialog.Builder(this)
            .setTitle(plan.label + " · Sync settings")
            .setView(scroll)
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Save", null)
            .show();
    d.getButton(-1)
        .setOnClickListener(
            v -> {
              if (plan.syncs() && !plan.all && plan.paths.isEmpty()) {
                Toast.makeText(this, "Select files or folders first", Toast.LENGTH_SHORT).show();
                return;
              }
              plan.wifi = wifi.isChecked();
              plan.automatic = plan.syncs() && automatic.isChecked();
              Runnable save =
                  () -> {
                    try {
                      plan.save(this);
                      AutoSync.schedule(this);
                    } catch (Exception ex) {
                      plan.automatic = false;
                      plan.save(this);
                      Toast.makeText(
                              this,
                              "Could not schedule background sync. Manual sync remains available.",
                              Toast.LENGTH_LONG)
                          .show();
                    }
                    d.dismiss();
                    if (active == null || plan.disabled()) dashboard();
                    else library();
                  };
              if (plan.automatic) {
                if (!Environment.isExternalStorageManager()) {
                  confirmSync(plan);
                  return;
                }
                new AlertDialog.Builder(this)
                    .setTitle("Enable automatic sync?")
                    .setMessage(
                        plan.summary()
                            + "\n"
                            + plan.location
                            + "\n\n"
                            + SyncPlan.HELP[plan.index()])
                    .setPositiveButton("Enable", (x, y) -> save.run())
                    .setNegativeButton("Cancel", null)
                    .show();
              } else save.run();
            });
  }

  void choosePaths(SyncPlan plan, Runnable refresh) {
    TreeSet<String> items = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
    if (plan.id.equals(active)) items.addAll(titles);
    if (items.isEmpty())
      items.addAll(
          getSharedPreferences(plan.prefs(), 0).getStringSet("listing", Collections.emptySet()));
    items.addAll(plan.paths);
    if (Environment.isExternalStorageManager()) collectLocal(plan.root(), "", items);
    if (items.isEmpty()) {
      new AlertDialog.Builder(this)
          .setTitle("No files listed yet")
          .setMessage(
              "Browse this share first to load its file list. Tap the connection status"
                  + " for its device ID.")
          .setPositiveButton("OK", null)
          .show();
      return;
    }
    String[] options = items.toArray(new String[0]);
    boolean[] checked = new boolean[options.length];
    for (int i = 0; i < options.length; i++) checked[i] = plan.paths.contains(options[i]);
    new AlertDialog.Builder(this)
        .setTitle("Select paths · folders include contents")
        .setMultiChoiceItems(options, checked, (d, i, on) -> checked[i] = on)
        .setNegativeButton("Cancel", null)
        .setPositiveButton(
            "Done",
            (d, which) -> {
              plan.paths.clear();
              for (int i = 0; i < options.length; i++) {
                if (!checked[i]) continue;
                String path = options[i];
                boolean covered = false;
                for (int k = path.indexOf('/');
                    k >= 0 && k < path.length() - 1;
                    k = path.indexOf('/', k + 1)) {
                  if (plan.paths.contains(path.substring(0, k + 1))) {
                    covered = true;
                    break;
                  }
                }
                if (!covered) plan.paths.add(path);
              }
              refresh.run();
            })
        .show();
  }

  void collectLocal(File dir, String prefix, Set<String> items) {
    File[] children = dir.listFiles();
    if (children == null) return;
    for (File file : children) {
      if (!Engine.valid(file.getName()) || java.nio.file.Files.isSymbolicLink(file.toPath()))
        continue;
      String name = prefix + file.getName();
      if (file.isDirectory()) {
        items.add(name + "/");
        collectLocal(file, name + "/", items);
      } else items.add(name);
    }
  }

  void confirmSync(SyncPlan plan) {
    if (!Environment.isExternalStorageManager()) {
      new AlertDialog.Builder(this)
          .setTitle("Allow file access")
          .setMessage(
              "Syncthing needs Android’s All files access to sync editable copies in "
                  + plan.location
                  + ". Enable it, then return to the app. On-demand browsing works without"
                  + " it.")
          .setNegativeButton("Cancel", null)
          .setPositiveButton(
              "Settings",
              (d, i) ->
                  startActivity(
                      new Intent(
                          android.provider.Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                          Uri.parse("package:" + getPackageName()))))
          .show();
      return;
    }
    new AlertDialog.Builder(this)
        .setTitle(plan.summary())
        .setMessage(
            SyncPlan.HELP[plan.index()]
                + "\n\n"
                + plan.location
                + "\n\n"
                + (plan.all ? "Includes all folders and files." : TextUtils.join("\n", plan.paths)))
        .setNegativeButton("Cancel", null)
        .setPositiveButton("Start sync", (d, i) -> runSync(plan))
        .show();
  }

  void runSync(SyncPlan plan) {
    int g = ++generation;
    preview = true;
    getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
    base.removeAllViews();
    add(label(plan.label, 30, INK));
    TextView summary = label(plan.summary(), 18, TEAL);
    summary.setPadding(0, dp(20), 0, dp(10));
    add(summary);
    add(label(plan.location, 15, INK));
    status = label("Starting…", 17, TEAL);
    status.setPadding(0, dp(30), 0, dp(12));
    add(status);
    TextView notes = label("Keep this screen open. Files are rescanned every 30 seconds.", 15, INK);
    fill(notes);
    add(
        button(
            active == null ? "Stop and return to folders" : "Stop and return to library",
            this::library));
    io.execute(
        () -> {
          try {
            if (g != generation) return;
            client.sync(plan.root(), plan);
            while (g == generation) {
              JSONObject info = new JSONObject(client.get("db/status?folder=" + plan.id));
              JSONObject remote =
                  new JSONObject(
                      client.get(
                          "db/completion?folder=" + plan.id + "&device=" + client.profile.peer));
              String state;
              if (!info.optString("error").isEmpty() || info.optInt("errors") > 0)
                state = "Folder error · " + info.optString("error");
              else if (!client.connected()) state = "Connecting to the server…";
              else if (!"valid".equals(remote.optString("remoteState")))
                state = "Waiting for the server to share this folder…";
              else if (!"idle".equals(info.optString("state"))) state = "Syncing…";
              else if (!plan.mode.equals("sendonly") && info.optInt("needTotalItems") > 0)
                state = "Waiting for downloads";
              else if (!plan.mode.equals("receiveonly") && remote.optInt("needItems") > 0)
                state = "Waiting for server confirmation";
              else state = "Connected · idle";
              String message =
                  state
                      + "\n\n"
                      + info.optInt("localFiles")
                      + " files on phone  ·  "
                      + android.text.format.Formatter.formatFileSize(
                          this, info.optLong("localBytes"));
              if (plan.mode.equals("receiveonly") && info.optInt("receiveOnlyTotalItems") > 0)
                message += "\nLocal changes kept on phone";
              String text = message;
              ui(g, () -> status.setText(text));
              for (int t = 0; t < 15 && g == generation; t++) Thread.sleep(100);
            }
          } catch (Exception e) {
            ui(
                g,
                () -> {
                  getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
                  status.setText("Sync stopped · " + e.getMessage());
                });
          } finally {
            try {
              client.stopEngine();
            } catch (Exception ignored) {
            }
          }
        });
  }

  void deviceInfo() {
    try {
      if (deviceId == null) return;
      String id = deviceId;
      new android.app.AlertDialog.Builder(this)
          .setTitle("Phone device ID")
          .setMessage(
              "Share the desired folders with this phone on the server. Keep the server in Receive"
                  + " Encrypted mode.\n\n"
                  + id)
          .setPositiveButton(
              "Copy ID",
              (d, i) ->
                  getSystemService(android.content.ClipboardManager.class)
                      .setPrimaryClip(android.content.ClipData.newPlainText("Device ID", id)))
          .setNegativeButton("Close", null)
          .show();
    } catch (Exception ignored) {
    }
  }

  void filter() {
    String label = SyncPlan.load(this, active).label;
    crumb.setText(
        !query.isEmpty()
            ? "‹  All results   ·   Clear search"
            : folder.isEmpty()
                ? label + "   /"
                : "‹  " + label + "  /  " + folder.replace("/", "  /  "));
    shown = new ArrayList<>();
    for (String path : titles) {
      if (query.isEmpty()) {
        if (path.startsWith(folder)
            && path.length() > folder.length()
            && new File(path)
                .getName()
                .equals(
                    path.substring(folder.length(), path.length() - (path.endsWith("/") ? 1 : 0))))
          shown.add(path);
      } else if (path.toLowerCase(Locale.ROOT).contains(query.toLowerCase(Locale.ROOT)))
        shown.add(path);
    }
    shown.sort(Comparator.comparing(x -> !x.endsWith("/")));
    Set<String> downloaded = new HashSet<>(new Downloads(this, active).copies(""));
    list.setAdapter(
        new ArrayAdapter<String>(this, 0, shown) {
          public View getView(int i, View v, ViewGroup parent) {
            if (v == null) v = getLayoutInflater().inflate(R.layout.listview_file, parent, false);
            String path = getItem(i);
            boolean dir = path.endsWith("/");
            TextView title = v.findViewById(R.id.file_label),
                detail = v.findViewById(R.id.file_size);

            title.setTextColor(INK);
            title.setTextSize(17);
            title.setEllipsize(TextUtils.TruncateAt.MIDDLE);
            String size =
                dir
                    ? "Folder"
                    : android.text.format.Formatter.formatFileSize(Main.this, sizes.get(path));
            FileRow.bind(
                v,
                new File(path).getName(),
                (query.isEmpty() ? size : path)
                    + (downloaded.contains(path) ? "  ·  Downloaded" : ""),
                dir,
                PreviewProvider.mime(path).startsWith("image/"));
            detail.setTextColor(TEAL);
            ImageView icon = v.findViewById(R.id.file_icon);
            icon.setColorFilter(TEAL);
            return v;
          }
        });
  }

  @Override
  public void onActivityResult(int request, int result, Intent intent) {
    super.onActivityResult(request, result, intent);
    if (result != RESULT_OK || intent == null || intent.getData() == null) return;
    Uri uri = intent.getData();
    if (request == 2 && saving != null) {
      String path = saving;
      pending = () -> open(path, uri);
    }
    if (request == 1)
      pending =
          () -> {
            String name = "";
            try (android.database.Cursor c =
                getContentResolver()
                    .query(
                        uri,
                        new String[] {android.provider.OpenableColumns.DISPLAY_NAME},
                        null,
                        null,
                        null)) {
              if (c != null && c.moveToFirst()) name = c.getString(0);
            } catch (Exception ignored) {
            }
            prompt(uri, name);
          };
  }

  void addMenu() {
    SyncPlan plan = SyncPlan.load(this, active);
    if (!plan.canUpload()) return;
    new AlertDialog.Builder(this)
        .setTitle("Add to " + plan.label + " / " + folder)
        .setItems(
            new String[] {"Upload file", "Create folder"},
            (dialog, index) -> {
              if (index == 0)
                startActivityForResult(
                    new Intent(Intent.ACTION_OPEN_DOCUMENT)
                        .addCategory(Intent.CATEGORY_OPENABLE)
                        .setType("*/*"),
                    1);
              else prompt(null, "");
            })
        .setNegativeButton("Cancel", null)
        .show();
  }

  void saveAs(String path) {
    saving = path;
    startActivityForResult(
        new Intent(Intent.ACTION_CREATE_DOCUMENT)
            .addCategory(Intent.CATEGORY_OPENABLE)
            .setType(PreviewProvider.mime(path))
            .putExtra(Intent.EXTRA_TITLE, new File(path).getName()),
        2);
  }

  static List<String> targets(String path, List<String> listing) {
    List<String> files = new ArrayList<>();
    for (String entry : listing) {
      if (entry.endsWith("/")) continue;
      if (path.endsWith("/") ? entry.startsWith(path) : path.equals(entry)) files.add(entry);
    }
    return files;
  }

  AlertDialog itemMenu(String path) {
    boolean directory = path.endsWith("/");
    Downloads copies = new Downloads(this, active);
    List<String> files = targets(path, titles);
    List<String> saved = copies.copies(path);
    LinkedHashMap<String, Runnable> actions = new LinkedHashMap<>();
    actions.put(
        "Download",
        () -> {
          if (files.isEmpty()) {
            Toast.makeText(this, "No visible files in this folder", Toast.LENGTH_SHORT).show();
            return;
          }
          if (!directory) {
            downloadCopies(path, files, copies);
            return;
          }
          long bytes = 0;
          for (String file : files) bytes += sizes.getOrDefault(file, 0L);
          new AlertDialog.Builder(this)
              .setTitle("Download folder?")
              .setMessage(
                  files.size()
                      + " visible files  ·  "
                      + android.text.format.Formatter.formatFileSize(this, bytes)
                      + "\n\nDownloads/Syncthing/"
                      + copies.id
                      + "/"
                      + path
                      + "\n\nPreviously downloaded copies are skipped.")
              .setPositiveButton("Download", (d, i) -> downloadCopies(path, files, copies))
              .setNegativeButton("Cancel", null)
              .show();
        });
    if (!directory) actions.put("Save as…", () -> saveAs(path));
    if (!saved.isEmpty()) {
      if (!directory)
        actions.put(
            "Open downloaded copy",
            () -> {
              try {
                Uri uri = copies.find(path);
                if (uri == null) throw new IOException();
                startActivity(
                    new Intent(Intent.ACTION_VIEW)
                        .setDataAndType(uri, PreviewProvider.mime(path))
                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION));
              } catch (Exception ex) {
                Toast.makeText(
                        this, "Copy or viewer unavailable. Check Downloads.", Toast.LENGTH_LONG)
                    .show();
              }
            });
      actions.put(
          "Delete from phone",
          () ->
              new AlertDialog.Builder(this)
                  .setTitle("Delete downloaded " + (saved.size() == 1 ? "copy?" : "copies?"))
                  .setMessage(
                      "Remove "
                          + saved.size()
                          + " downloaded "
                          + (saved.size() == 1 ? "file" : "files")
                          + " from this phone, including any edits to those copies? Files on"
                          + " the server and your PC will stay unchanged.")
                  .setNegativeButton("Cancel", null)
                  .setPositiveButton(
                      "Delete from phone",
                      (d, i) -> {
                        int g = transfer(path);
                        status.setText("Removing local copies…");
                        io.execute(
                            () -> {
                              try {
                                int count = copies.remove(saved);
                                done(
                                    g,
                                    count == 0
                                        ? "No local copies found"
                                        : "Removed " + count + " from phone");
                              } catch (Exception ex) {
                                done(g, "Some downloads could not be removed");
                              }
                            });
                      })
                  .show());
    }
    SyncPlan plan = SyncPlan.load(this, active);
    String snapshot = indexSnapshot;
    if (plan.canUpload())
      actions.put("Delete from shared folder…", () -> confirmSharedDelete(plan, path, snapshot));
    String[] labels = actions.keySet().toArray(new String[0]);
    return new AlertDialog.Builder(this)
        .setTitle(new File(path).getName())
        .setItems(labels, (d, i) -> actions.get(labels[i]).run())
        .setNegativeButton("Cancel", null)
        .show();
  }

  void confirmSharedDelete(SyncPlan plan, String path, String snapshot) {
    try {
      SharedDelete deletion = new SharedDelete(plan.id, path, snapshot);
      String size = android.text.format.Formatter.formatFileSize(this, deletion.bytes);
      AlertDialog confirm =
          new AlertDialog.Builder(this)
              .setTitle("Delete from shared folder?")
              .setMessage(
                  plan.label
                      + " ("
                      + plan.id
                      + ") / "
                      + path
                      + "\n\n"
                      + (path.endsWith("/")
                          ? "This includes all contents (" + deletion.files + " files). "
                          : "")
                      + "This deletion goes to the server and can remove files from your PC and other"
                      + " synced devices. Separate downloads stay on this phone.\n\n"
                      + "Syncthing needs a temporary copy ("
                      + size
                      + ") to verify the selection.")
              .setNegativeButton("Cancel", null)
              .setPositiveButton(
                  "Delete shared",
                  (d, i) -> {
                    if (!plan.id.equals(active) || !SyncPlan.load(this, active).canUpload()) return;
                    int g = transfer(path);
                    io.execute(
                        () -> {
                          try {
                            deletion.execute(client, progress(g));
                            done(g, "Shared deletion confirmed by the server");
                          } catch (Exception ex) {
                            ui(
                                g,
                                () -> {
                                  getWindow()
                                      .clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
                                  status.setText(
                                      deletion.submitted
                                          ? "Deletion unconfirmed. Refresh and check the server"
                                                + " before retrying."
                                          : "Deletion stopped. Refresh the folder and check the"
                                                + " connection.");
                                });
                          }
                        });
                  })
              .show();
      confirm.getButton(-1).setTextColor(0xffa42922);
    } catch (Exception ex) {
      Toast.makeText(
              this,
              ex instanceof IOException ? ex.getMessage() : "Refresh and review the selection.",
              Toast.LENGTH_LONG)
          .show();
    }
  }

  void downloadCopies(String path, List<String> files, Downloads copies) {
    int g = transfer(path);
    io.execute(
        () -> {
          int saved = 0;
          try {
            for (int i = 0; i < files.size() && g == generation; i++) {
              String file = files.get(i);
              String prefix = (i + 1) + " of " + files.size() + "  ·  " + new File(file).getName();
              Engine.Progress current =
                  new Engine.Progress() {
                    public boolean active() {
                      return generation == g;
                    }

                    public void update(String msg) {
                      ui(g, () -> status.setText(prefix + "\n" + msg));
                    }
                  };
              current.update("Saving to Downloads/Syncthing/" + copies.id);
              if (copies.save(client, file, current)) saved++;
            }
            done(
                g,
                saved == 0
                    ? "Already downloaded"
                    : saved + " saved in Downloads/Syncthing/" + copies.id);
          } catch (Exception ex) {
            int finished = saved;
            ui(
                g,
                () -> {
                  getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
                  status.setText(
                      "Download stopped after "
                          + finished
                          + " new files. Completed copies are safe. Retry to continue.");
                });
          }
        });
  }

  void prompt(Uri uri, String suggested) {
    if (active == null || !SyncPlan.load(this, active).canUpload()) return;
    EditText field = new EditText(this);
    field.setSingleLine();
    field.setText(suggested);
    AlertDialog dialog =
        new AlertDialog.Builder(this)
            .setTitle(uri == null ? "New folder" : "Upload file")
            .setMessage(SyncPlan.load(this, active).label + " / " + folder)
            .setView(field)
            .setNegativeButton("Cancel", null)
            .setPositiveButton(uri == null ? "Create" : "Upload", null)
            .show();
    dialog
        .getButton(-1)
        .setOnClickListener(
            v -> {
              String name = field.getText().toString();
              if (!Engine.valid(name)) {
                field.setError("Choose a visible name without slashes or outer spaces");
                return;
              }
              String path = folder + name;
              for (String item : titles)
                if (item.equalsIgnoreCase(path) || item.equalsIgnoreCase(path + "/")) {
                  field.setError("Name already used");
                  return;
                }
              dialog.dismiss();
              int g = transfer(path);
              io.execute(
                  () -> {
                    try (InputStream in =
                        uri == null ? null : getContentResolver().openInputStream(uri)) {
                      if (uri != null && in == null) throw new IOException();
                      client.upload(path, in, progress(g));
                      done(g, "Confirmed by server");
                    } catch (Exception e) {
                      ui(
                          g,
                          () ->
                              status.setText(
                                  e instanceof java.nio.file.FileAlreadyExistsException
                                      ? "Name already used"
                                      : "Upload unconfirmed. Refresh before retrying."));
                    }
                  });
            });
  }

  Engine.Progress progress(int g) {
    return new Engine.Progress() {
      public boolean active() {
        return g == generation;
      }

      public void update(String msg) {
        ui(g, () -> status.setText(msg));
      }
    };
  }

  void done(int g, String message) {
    ui(
        g,
        () -> {
          Toast.makeText(this, message, Toast.LENGTH_SHORT).show();
          library();
        });
  }

  void ui(int g, Runnable r) {
    runOnUiThread(
        () -> {
          if (g == generation) r.run();
        });
  }

  void error(int g, Exception e) {
    ui(
        g,
        () -> status.setText("Could not load · " + e.getClass().getSimpleName() + " · Try again"));
  }

  int transfer(String path) {
    int g = ++generation;
    getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
    preview = true;
    base.removeAllViews();
    add(button("‹  Library", this::library));
    TextView filename = label(new File(path).getName(), 18, INK);
    filename.setMaxLines(2);
    filename.setEllipsize(TextUtils.TruncateAt.END);
    add(filename);
    status = label("Preparing…", 15, TEAL);
    add(status);
    add(label("Keep Syncthing open until the transfer finishes.", 14, INK));
    return g;
  }

  void open(String path, Uri destination) {
    int g = transfer(path);
    io.execute(
        () -> {
          try {
            ParcelFileDescriptor fd = client.download(path, progress(g));
            if (destination == null && path.toLowerCase(Locale.ROOT).endsWith(".pdf")) {
              runOnUiThread(
                  () -> {
                    try {
                      if (g != generation) {
                        fd.close();
                        return;
                      }
                      pdf = new PdfRenderer(fd);
                      page = 0;
                      render();
                    } catch (Exception e) {
                      try {
                        fd.close();
                      } catch (Exception ignored) {
                      }
                      error(g, e);
                    }
                  });
              return;
            }
            String id = UUID.randomUUID().toString();
            File dir = new File(getCacheDir(), "preview");
            dir.mkdirs();
            try (InputStream in = new ParcelFileDescriptor.AutoCloseInputStream(fd);
                OutputStream out =
                    destination != null
                        ? getContentResolver().openOutputStream(destination, "wt")
                        : new FileOutputStream(new File(dir, id))) {
              byte[] buffer = new byte[65536];
              for (int n; (n = in.read(buffer)) != -1; ) out.write(buffer, 0, n);
            }
            if (destination != null) {
              done(g, "Copy saved");
              return;
            }
            Uri uri =
                new Uri.Builder()
                    .scheme("content")
                    .authority(getPackageName() + ".preview")
                    .appendPath(id)
                    .appendPath(new File(path).getName())
                    .build();
            ui(
                g,
                () -> {
                  try {
                    startActivity(
                        new Intent(Intent.ACTION_VIEW)
                            .setDataAndType(uri, PreviewProvider.mime(path))
                            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION));
                  } catch (Exception e) {
                    status.setText("No viewer installed. Hold the file in the library to save it.");
                  }
                });
          } catch (Exception e) {
            error(g, e);
          }
        });
  }

  void render() {
    getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
    while (base.getChildCount() > 3) base.removeViewAt(3);
    try (PdfRenderer.Page p = pdf.openPage(page)) {
      int w = Math.min(2200, Math.max(1200, getResources().getDisplayMetrics().widthPixels * 2));
      double ratio = (double) p.getHeight() / p.getWidth();
      w = Math.min(w, (int) Math.sqrt(6500000 / ratio));
      bitmap =
          Bitmap.createBitmap(
              Math.max(1, w), Math.max(1, (int) (w * ratio)), Bitmap.Config.ARGB_8888);
      bitmap.eraseColor(Color.WHITE);
      p.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY);
    }
    FrameLayout viewport = new FrameLayout(this);
    ImageView img = new ImageView(this);
    img.setImageBitmap(bitmap);
    img.setScaleType(ImageView.ScaleType.FIT_CENTER);
    viewport.addView(img, new FrameLayout.LayoutParams(-1, -1));
    fill(viewport);
    status.setText("Page " + (page + 1) + " of " + pdf.getPageCount() + "    ·    Pinch to zoom");
    LinearLayout nav = new LinearLayout(this);
    nav.setGravity(Gravity.CENTER);
    nav.setShowDividers(LinearLayout.SHOW_DIVIDER_MIDDLE);
    GradientDrawable spacer = new GradientDrawable();
    spacer.setColor(Color.TRANSPARENT);
    spacer.setSize(dp(8), 1);
    nav.setDividerDrawable(spacer);
    nav.addView(
        button(
            "Previous",
            () -> {
              if (page > 0) {
                page--;
                render();
              }
            }));
    nav.addView(
        button(
            "Go to",
            () -> {
              EditText input = new EditText(this);
              input.setInputType(2);
              new android.app.AlertDialog.Builder(this)
                  .setTitle("Page number")
                  .setView(input)
                  .setPositiveButton(
                      "Go",
                      (d, i) -> {
                        try {
                          page =
                              Math.max(
                                  0,
                                  Math.min(
                                      pdf.getPageCount() - 1,
                                      Integer.parseInt(input.getText().toString()) - 1));
                          render();
                        } catch (Exception ignored) {
                        }
                      })
                  .show();
            }));
    nav.addView(
        button(
            "Next",
            () -> {
              if (page + 1 < pdf.getPageCount()) {
                page++;
                render();
              }
            }));
    add(nav);
    ScaleGestureDetector pinch =
        new ScaleGestureDetector(
            this,
            new ScaleGestureDetector.SimpleOnScaleGestureListener() {
              public boolean onScale(ScaleGestureDetector d) {
                float s = Math.max(1, Math.min(4, img.getScaleX() * d.getScaleFactor()));
                img.setScaleX(s);
                img.setScaleY(s);
                return true;
              }
            });
    img.setOnTouchListener(
        new View.OnTouchListener() {
          float x, y;

          public boolean onTouch(View v, MotionEvent e) {
            pinch.onTouchEvent(e);
            if (e.getActionMasked() == 2 && e.getPointerCount() == 1) {
              float s = (v.getScaleX() - 1) / 2, a = v.getWidth() * s, b = v.getHeight() * s;
              v.setTranslationX(Math.max(-a, Math.min(a, v.getTranslationX() + e.getRawX() - x)));
              v.setTranslationY(Math.max(-b, Math.min(b, v.getTranslationY() + e.getRawY() - y)));
            }
            x = e.getRawX();
            y = e.getRawY();
            return true;
          }
        });
  }
}
