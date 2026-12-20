import { WebPlugin } from '@capacitor/core';

import type { CapacitorChooseVideoPlugin } from './definitions';

export class CapacitorChooseVideoWeb extends WebPlugin implements CapacitorChooseVideoPlugin {
  async echo(options: { value: string }): Promise<{ value: string }> {
    console.log('ECHO: ', options);
    return options;
  }

  async requestFilesystemAccess(): Promise<{ hasPermission: boolean }> {
    return { hasPermission: true };
  }

  async getVideo(): Promise<{ path: string }> {
    return { path: '' };
  }
}
