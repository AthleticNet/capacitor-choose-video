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

import org.json.JSONException;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.Locale;

import com.getcapacitor.JSArray;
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
                        alias = "photos",
                        strings = {Manifest.permission.READ_EXTERNAL_STORAGE}
                )
        }
)
public class CapacitorChooseVideo extends Plugin {
  private static final String TAG = "CapacitorChooseVideo";
  private static final String CACHE_DIR = "choose-video";
  private static final String CANCELLED = "CANCELLED";
  private static final String CAMERA = "camera";
  private static final String PHOTOS = "photos";

  private final ExecutorService copyExecutor = Executors.newSingleThreadExecutor();

  @PluginMethod()
  public void getVideo(PluginCall call) {
    openVideos(call);
  }

  /**
   * On Android 13+ storage permission can't be granted and isn't needed (the Photo Picker needs none),
   * so photos is reported as granted and only camera is checked. Earlier versions use the default.
   */
  @Override
  @PluginMethod
  public void checkPermissions(PluginCall call) {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
      call.resolve(permissionStatus());
    } else {
      super.checkPermissions(call);
    }
  }

  @Override
  @PluginMethod
  public void requestPermissions(PluginCall call) {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
      super.requestPermissions(call);
      return;
    }
    JSArray requested = call.getArray("permissions");
    boolean wantsCamera = true;
    if (requested != null) {
      try {
        wantsCamera = requested.toList().contains(CAMERA);
      } catch (JSONException e) {
        wantsCamera = true;
      }
    }
    if (wantsCamera && getPermissionState(CAMERA) != PermissionState.GRANTED) {
      requestPermissionForAlias(CAMERA, call, "permissionsCallback");
    } else {
      call.resolve(permissionStatus());
    }
  }

  @PermissionCallback
  private void permissionsCallback(PluginCall call) {
    call.resolve(permissionStatus());
  }

  /** Android 13+ status: camera as the system reports it, photos always granted. */
  private JSObject permissionStatus() {
    JSObject ret = new JSObject();
    ret.put(CAMERA, getPermissionState(CAMERA).toString());
    ret.put(PHOTOS, PermissionState.GRANTED.toString());
    return ret;
  }

  /** @deprecated Use requestPermissions; kept for apps that still call it. */
  @Deprecated
  @PluginMethod()
  public void requestFilesystemAccess(PluginCall call) {
    if (android.os.Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
      if (!(getPermissionState("camera") == PermissionState.GRANTED)) {
        requestPermissionForAlias("camera", call, "requestFilesystemAccessPermsCameraOnlyCallback");
      } else {
        returnFilesystemAccess(call);
      }
    } else {
      if (!(getPermissionState("camera") == PermissionState.GRANTED || getPermissionState(PHOTOS) == PermissionState.GRANTED)) {
        requestPermissionForAliases(new String[]{CAMERA, PHOTOS}, call, "requestFilesystemAccessPermsCallback");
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
      call.reject("User cancelled photos app", CANCELLED);
      return;
    }

    // Videos can be large: copy off the main thread.
    copyExecutor.execute(() -> {
      try {
        File copy = copyToCache(uri);
        JSObject ret = new JSObject();
        ret.put("path", Uri.fromFile(copy).toString());
        ret.put("name", copy.getName());
        ret.put("size", copy.length());
        ret.put("mimeType", mimeTypeFor(copy, getContext().getContentResolver().getType(uri)));
        call.resolve(ret);
      } catch (Exception e) {
        Log.e(TAG, "Could not copy picked video", e);
        call.reject("Could not read the chosen video", e);
      }
    });
  }

  @Override
  protected void handleOnDestroy() {
    // Lets a copy in progress finish, then stops the thread so a recreated bridge doesn't leak it.
    copyExecutor.shutdown();
    super.handleOnDestroy();
  }

  /**
   * Copies the picked content URI into cache/choose-video/, so the app gets a plain file:// path it
   * can read and upload. Copies are never deleted here: apps may keep the path and upload later
   * (for example after being offline), so cleaning up is left to the app and the system.
   */
  private File copyToCache(Uri uri) throws IOException {
    ContentResolver resolver = getContext().getContentResolver();
    File dir = new File(getContext().getCacheDir(), CACHE_DIR);
    if (!dir.mkdirs() && !dir.isDirectory()) {
      throw new IOException("Could not create " + dir);
    }

    File out = uniqueFile(dir, fileNameFor(resolver, uri));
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

  /** The picked file's display name, made safe, with a lowercase extension (added from the MIME type if missing). */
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
      name = name.replaceAll("[\\\\/:*?\"<>|]", "_").trim();
    }
    if (name == null || name.isEmpty()) {
      name = "video";
    }

    int dot = name.lastIndexOf('.');
    String stem = dot > 0 ? name.substring(0, dot) : name;
    String ext = dot > 0 && dot < name.length() - 1 ? name.substring(dot + 1) : null;
    if (ext == null) {
      ext = MimeTypeMap.getSingleton().getExtensionFromMimeType(resolver.getType(uri));
    }
    return stem + "." + (ext != null ? ext.toLowerCase(Locale.ROOT) : "mp4");
  }

  private String mimeTypeFor(File file, String reported) {
    if (reported != null && reported.startsWith("video/")) {
      return reported;
    }
    String name = file.getName();
    String fromExt = MimeTypeMap.getSingleton().getMimeTypeFromExtension(name.substring(name.lastIndexOf('.') + 1));
    return fromExt != null ? fromExt : "video/mp4";
  }

  /** Keeps the name if it is free, otherwise adds a timestamp before the extension. */
  private File uniqueFile(File dir, String name) {
    File file = new File(dir, name);
    if (!file.exists()) {
      return file;
    }
    int dot = name.lastIndexOf('.');
    return new File(dir, name.substring(0, dot) + "-" + System.currentTimeMillis() + name.substring(dot));
  }

  @PermissionCallback
  private void requestFilesystemAccessPermsCallback(PluginCall call) {
    if (getPermissionState(PHOTOS) == PermissionState.GRANTED && getPermissionState(CAMERA) == PermissionState.GRANTED) {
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
