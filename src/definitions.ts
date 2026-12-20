export interface CapacitorChooseVideoPlugin {
  echo(options: { value: string }): Promise<{ value: string }>;
  requestFilesystemAccess(): Promise<{ hasPermission: boolean }>;
  /** Opens the system video picker and resolves with a file:// path to the chosen video. */
  getVideo(options?: { value?: string }): Promise<{ path: string }>;
}
