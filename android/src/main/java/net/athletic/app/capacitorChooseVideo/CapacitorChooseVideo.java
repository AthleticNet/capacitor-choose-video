package net.athletic.app.capacitorChooseVideo;

import android.Manifest;
import android.app.Activity;
import android.content.ContentResolver;
import android.content.Intent;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.provider.OpenableColumns;
import android.util.Log;
import android.webkit.MimeTypeMap;

import androidx.activity.result.ActivityResult;
import androidx.activity.result.PickVisualMediaRequest;
import androidx.activity.result.contract.ActivityResultContracts;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import com.getcapacitor.JSObject;
import com.getcapacitor.PermissionState;
import com.getcapacitor.Plugin;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.CapacitorPlugin;
import com.getcapacitor.annotation.Permission;
import com.getcapacitor.annotation.PermissionCallback;
import com.getcapacitor.annotation.ActivityCallback;

// Dev note: If the com.getcapacitor files ever say things like "cannot resolve symbol",
// 1. Close Android Studtio
// 2. go to android/ folder and run rm -R gradle .gradle
// 3. reopen android studio.
// See Bryan Herbst note at bottom of this page here: https://groups.google.com/forum/#!topic/adt-dev/kOccJ1Pfnhk

@CapacitorPlugin(
        name = "CapacitorChooseVideo",
        permissions = {
                @Permission(
                        alias = "camera",
                        strings = {Manifest.permission.CAMERA}
                ),
                @Permission(
                        alias = "storage",
                        strings = {Manifest.permission.READ_EXTERNAL_STORAGE}
                )
        }
)
public class CapacitorChooseVideo extends Plugin {
  private static final String TAG = "CapacitorChooseVideo";
  private static final String CACHE_DIR = "choose-video";

  private final ExecutorService copyExecutor = Executors.newSingleThreadExecutor();

  @PluginMethod()
  public void echo(PluginCall call) {
    String value = call.getString("value");

    JSObject ret = new JSObject();
    ret.put("value", value);
    call.resolve(ret);
  }

  @PluginMethod()
  public void getVideo(PluginCall call) {
    openVideos(call);
  }

  @PluginMethod()
  public void requestFilesystemAccess(PluginCall call) {
    if (android.os.Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
      if (!(getPermissionState("camera") == PermissionState.GRANTED)) {
        requestPermissionForAlias("camera", call, "requestFilesystemAccessPermsCameraOnlyCallback");
      } else {
        returnFilesystemAccess(call);
      }
    } else {
      if (!(getPermissionState("camera") == PermissionState.GRANTED || getPermissionState("storage") == PermissionState.GRANTED)) {
        requestPermissionForAliases(new String[]{"camera", "storage"}, call, "requestFilesystemAccessPermsCallback");
      } else {
        returnFilesystemAccess(call);
      }
    }
  }

  public void openVideos(final PluginCall call) {
    // The system Photo Picker needs no storage or media permission. On devices without it,
    // the contract falls back to the document picker.
    PickVisualMediaRequest request = new PickVisualMediaRequest.Builder()
        .setMediaType(ActivityResultContracts.PickVisualMedia.VideoOnly.INSTANCE)
        .build();
    Intent intent = new ActivityResultContracts.PickVisualMedia().createIntent(getContext(), request);
    startActivityForResult(call, intent, "processPickedVideo");
  }

  public void returnFilesystemAccess(final PluginCall call) {
    JSObject ret = new JSObject();
    ret.put("hasPermission", true);

    Log.i("permissionReturn", ret.toString());

    call.resolve(ret);
  }

  @ActivityCallback
  public void processPickedVideo(PluginCall call, ActivityResult result) {
    Intent data = result.getData();
    Uri uri = data == null ? null : data.getData();
    if (result.getResultCode() != Activity.RESULT_OK || uri == null) {
      call.reject("User cancelled photos app");
      return;
    }

    // Videos can be large: copy off the main thread.
    copyExecutor.execute(() -> {
      try {
        File copy = copyToCache(uri);
        JSObject ret = new JSObject();
        ret.put("path", Uri.fromFile(copy).toString());
        call.resolve(ret);
      } catch (Exception e) {
        Log.e(TAG, "Could not copy picked video", e);
        call.reject("Could not read the chosen video", e);
      }
    });
  }

  /**
   * Copies the picked content URI into the app cache, so the app gets a plain file:// path it
   * can read and upload. Each pick gets its own folder; folders older than a day are removed.
   */
  private File copyToCache(Uri uri) throws IOException {
    ContentResolver resolver = getContext().getContentResolver();
    File root = new File(getContext().getCacheDir(), CACHE_DIR);
    deleteOldPicks(root);

    File dir = new File(root, String.valueOf(System.currentTimeMillis()));
    if (!dir.mkdirs() && !dir.isDirectory()) {
      throw new IOException("Could not create " + dir);
    }

    File out = new File(dir, fileNameFor(resolver, uri));
    try (InputStream in = resolver.openInputStream(uri); OutputStream os = new FileOutputStream(out)) {
      if (in == null) {
        throw new IOException("Could not open " + uri);
      }
      byte[] buffer = new byte[64 * 1024];
      int read;
      while ((read = in.read(buffer)) != -1) {
        os.write(buffer, 0, read);
      }
    }
    return out;
  }

  private String fileNameFor(ContentResolver resolver, Uri uri) {
    String name = null;
    try (Cursor cursor = resolver.query(uri, new String[] { OpenableColumns.DISPLAY_NAME }, null, null, null)) {
      if (cursor != null && cursor.moveToFirst()) {
        name = cursor.getString(0);
      }
    } catch (Exception e) {
      Log.w(TAG, "Could not read display name for " + uri, e);
    }
    if (name != null) {
      // Keep only the last path segment and drop characters that are unsafe in file names.
      name = name.replaceAll("[\\\\/:*?\"<>|]", "_");
    }
    if (name == null || name.trim().isEmpty()) {
      name = "video";
    }
    if (!name.contains(".")) {
      String ext = MimeTypeMap.getSingleton().getExtensionFromMimeType(resolver.getType(uri));
      name = name + "." + (ext != null ? ext : "mp4");
    }
    return name;
  }

  private void deleteOldPicks(File root) {
    File[] picks = root.listFiles();
    if (picks == null) {
      return;
    }
    long cutoff = System.currentTimeMillis() - TimeUnit.DAYS.toMillis(1);
    for (File pick : picks) {
      if (pick.lastModified() < cutoff) {
        deleteRecursively(pick);
      }
    }
  }

  private void deleteRecursively(File file) {
    File[] children = file.listFiles();
    if (children != null) {
      for (File child : children) {
        deleteRecursively(child);
      }
    }
    if (!file.delete()) {
      Log.w(TAG, "Could not delete " + file);
    }
  }

  @PermissionCallback
  private void requestFilesystemAccessPermsCallback(PluginCall call) {
    if (getPermissionState("storage") == PermissionState.GRANTED && getPermissionState("camera") == PermissionState.GRANTED) {
      returnFilesystemAccess(call);
    } else {
      call.reject("Filesystem and camera permissions are needed");
    }
  }

  @PermissionCallback
  private void requestFilesystemAccessPermsCameraOnlyCallback(PluginCall call) {
    if (getPermissionState("camera") == PermissionState.GRANTED) {
      returnFilesystemAccess(call);
    } else {
      call.reject("Camera permissions are needed");
    }
  }
}
