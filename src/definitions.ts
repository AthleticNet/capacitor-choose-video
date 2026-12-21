import type { PermissionState } from '@capacitor/core';

/** Error code `getVideo` rejects with when the user closes the picker without choosing a video. */
export const CANCELLED = 'CANCELLED';

export type ChooseVideoPermissionType = 'camera' | 'photos';

export interface PermissionStatus {
  /** Camera access, needed to record video. */
  camera: PermissionState;
  /**
   * Photo library access. Choosing a video does not need it (the system pickers work without it).
   * Limited access on iOS is reported as `granted`. On Android 13+ this is always `granted`.
   */
  photos: PermissionState;
}

export interface ChooseVideoPermissions {
  /** Which permissions to request. Defaults to all. */
  permissions?: ChooseVideoPermissionType[];
}

export interface GetVideoOptions {
  /** @deprecated Not used. Will be removed in a future major version. */
  value?: string;
}

export interface GetVideoResult {
  /**
   * `file://` path to a copy of the chosen video: in `tmp/` on iOS and `cache/choose-video/` on Android.
   * The plugin never deletes it; the system may clear these folders.
   */
  path: string;
  /** File name, with a lowercase extension. */
  name: string;
  /** Size in bytes. */
  size: number;
  /** MIME type, for example `video/quicktime` or `video/mp4`. */
  mimeType: string;
}

export interface CapacitorChooseVideoPlugin {
  /**
   * Opens the system video picker and copies the chosen video to a file the app can read.
   * Needs no permission. Rejects with code `CANCELLED` (message `User cancelled photos app`) when the user cancels.
   */
  getVideo(options?: GetVideoOptions): Promise<GetVideoResult>;

  checkPermissions(): Promise<PermissionStatus>;

  requestPermissions(permissions?: ChooseVideoPermissions): Promise<PermissionStatus>;

  /**
   * Requests camera access (and, before Android 13, storage access; on iOS, photo library access).
   * Resolves `{ hasPermission: true }` or rejects when denied.
   *
   * @deprecated Use `requestPermissions()` and check the returned states.
   */
  requestFilesystemAccess(): Promise<{ hasPermission: boolean }>;
}
