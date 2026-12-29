package net.syncthing.lite.adapters;

import android.view.View;
import android.widget.ImageView;
import android.widget.TextView;
import net.syncthing.lite.R;

/** A row can come from the Lite database or the native encrypted folder index. */
public final class FileRow {
  private FileRow() {}

  public static void bind(View row, String name, String detail, boolean directory, boolean image) {
    TextView title = row.findViewById(R.id.file_label);
    TextView subtitle = row.findViewById(R.id.file_size);
    ImageView icon = row.findViewById(R.id.file_icon);
    title.setText(name);
    subtitle.setText(detail);
    subtitle.setVisibility(detail == null ? View.GONE : View.VISIBLE);
    icon.setImageResource(
        directory
            ? R.drawable.ic_folder_black_24dp
            : image ? R.drawable.ic_image_black_24dp : android.R.drawable.ic_menu_agenda);
  }
}
