import { WebPlugin } from '@capacitor/core';

import type { CapacitorChooseVideoPlugin, GetVideoResult, PermissionStatus } from './definitions';

export class CapacitorChooseVideoWeb extends WebPlugin implements CapacitorChooseVideoPlugin {
  async getVideo(): Promise<GetVideoResult> {
    return { path: '', name: '', size: 0, mimeType: '' };
  }

  async checkPermissions(): Promise<PermissionStatus> {
    return { camera: 'granted', photos: 'granted' };
  }

  async requestPermissions(): Promise<PermissionStatus> {
    return this.checkPermissions();
  }

  async requestFilesystemAccess(): Promise<{ hasPermission: boolean }> {
    return { hasPermission: true };
  }
}
