# Experimental encrypted shares on Android

This isolated ARM64 test app reuses Lite’s file row layout and runs a native Syncthing engine. The standard APK is unchanged. Use only with disposable test data. There is no onboarding for a real account. The test provisions the first share and a single encrypted peer.

## Running the integration test

Use Linux with JDK 21, Android platform 35, build tools 36.0.0, platform tools, Python 3, zip, unzip and Syncthing 2.2 on PATH. Set JAVA_HOME and ANDROID_HOME. Set SYNCTHING_FORK_APK to the absolute path of the [Syncthing-Fork v2.2.0.2 ARM64 APK](https://github.com/researchxxl/syncthing-android/releases/tag/v2.2.0.2). The script checks its SHA-256 before extracting the [native engine](https://github.com/syncthing/syncthing/tree/v2.2.0). No APK or signing key is committed.

From this directory run `bash build.sh` to build the debug fixture or `bash test/roundtrip.sh` to build and run it on a dedicated ARM64 test device running Android 11 or later. Set ANDROID_SERIAL if necessary. The test generates three temporary identities, disables discovery, connects through adb reverse on port 26401, exercises two synthetic shares and removes the fixture on exit. It writes test downloads to shared storage. Never supply real credentials to this debuggable app.

## Prototype behavior

Each dashboard card represents a separate Syncthing folder ID. Use **Add folder** for an existing server share. Enter its exact ID and folder encryption password from the trusted PC or tablet. Use **Edit** to update the display name or password. Pick a unique internal storage path before the first sync. The path locks after pairing to protect against accidental deletes. Updating a password turns off automatic sync for that share. The app does not create shares on the server.

Tap **Browse** to load a share’s index. Tap a folder to enter it. Tap the path to go up. Search covers the whole library. PDFs open internally. Other files open in a compatible viewer with read-only access. The viewer can retain a copy. Return to Syncthing to clear preview files. Press and hold a file or folder for actions.

* **Download** saves a decrypted copy in `Downloads/Syncthing/<folder ID>`. Folder downloads include visible files in nested folders. Empty directories are skipped. Keep this screen open. Retry an interrupted folder download to pick up remaining files. Existing downloaded copies are skipped, so remove an old copy before downloading a newer version.
* **Save as…** uses the Android document picker for a separate file export.
* **Open downloaded copy** launches an installed viewer for the local file.
* **Delete from phone** asks for confirmation and removes only copies saved through **Download**, including any local edits. It leaves separately exported files and the shared library alone. For folders it removes the tracked copies inside them. Empty directories may remain.

* **Delete from shared folder…** is available only in On demand, Bidirectional and Upload only modes. Confirm the path in the dialog. This can remove the item from the server, PCs and all receiving devices. The app temporarily fetches the selected contents to build a disposable Syncthing index, so it needs free storage. It refuses folders with hidden or unsupported entries. A scan sends deletion records for the selected path. Confirmed deletion means the server acknowledged those records. If interrupted after submission, refresh and check the server before retrying. A device with local changes or a send-only folder may keep its copy.

In a writable share, tap **+** in the destination directory and choose **Upload file** or **Create folder**. Browse-only and download-only shares hide this button. Keep the app open until server confirmation. If interrupted, refresh before retrying. Existing names are refused. Avoid concurrent writes to the same name from other devices because Syncthing has no atomic create-if-absent across peers. Remote renaming is unavailable. Hidden names, control characters, backslashes and names with outer spaces are excluded. Transfers need temporary free space. Connection setup can take over a minute.

## Sync settings

Added shares start in **Browse only**. Open **Browse** once to load the file list, then in **Sync settings** choose a direction per share. Select individual paths, folders with all their descendants, or the entire library. Subfolders within a single share follow that share’s direction. Save, then press **Sync now** and review the confirmation. Android requires All files access for the native engine to work with editable files. Leaving the manual sync screen stops that session. With **Automatic background sync** enabled, Android schedules periodic work with a minimum interval of 15 minutes. Actual timing depends on the phone. Runs process one share at a time for up to about 150 seconds each. Opening the app interrupts background work. Use manual sync for a large first download. **Wi-Fi only** checks the active network before starting and stops a session when Wi-Fi drops.

* **Disabled** stops all transfers for this share and keeps local copies.
* **Browse only** allows viewing and saving files and folders, without uploads.
* **On demand** adds manual uploads and folder creation.

* **Bidirectional** sends and receives changes, including deletions.
* **Download only** receives remote changes and deletions. Local edits are kept on the phone and can block updates.
* **Upload only** sends phone changes and deletions. Remote edits can cause conflicts.

Synced copies are ordinary decrypted files in the chosen phone folder, by default `Documents/Syncthing/<folder ID>` for new shares. Use an empty directory for initial setup. For upload-only, initialize the folder with **Entire folder** selected, stop sync, copy files into that location and then select the paths to send. Keep the hidden .stfolder marker. Deselecting paths leaves existing copies in place. Switching to a sending mode can publish prior local edits. Ignore rules are generated by the app. Avoid editing .stignore manually.

## Implementation

The existing profile is migrated to AES-GCM with an Android Keystore key. Older builds cannot read the sealed profile. The index, device keys and names stay in app-private storage. While running, Syncthing needs a plaintext runtime configuration. A normal stop removes this copy. A crash may leave temporary files until the next start.

Each share has separate Keystore-protected password storage, selections, browsing and sync indexes. The sync screen uses a separate persistent index with native folder modes and selection rules. Browsing and opening use a receive-only index and ignore everything except the requested path. Upload uses a separate fresh send-only database and staging area. It checks the remote index, stages one entry, then waits for the encrypted peer to advertise the same version before reporting success. The engine stops before cleanup. The file picker, external viewer and Android lifecycle can interrupt foreground transfers.
