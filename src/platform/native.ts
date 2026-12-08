import { Capacitor, registerPlugin } from '@capacitor/core';
import type { SourceImage } from '../model';

export const isAndroid = (): boolean => Capacitor.isNativePlatform() && Capacitor.getPlatform() === 'android';
export interface NativeImage { uri: string; mediaUri: string | null; name: string; mime: string; size: number }
interface ManageStatus { supported: boolean; granted: boolean; reason: string }
interface NativePlugin {
  begin(options: { name: string; size: number }): Promise<{ token: string }>;
  append(options: { token: string; data: string; offset: number }): Promise<void>;
  finish(options: { token: string }): Promise<{ name: string; uri: string }>;
  abort(options: { token: string }): Promise<void>;
  pickImages(): Promise<{ images: NativeImage[] }>;
  openSource(options: { uri: string }): Promise<{ token: string }>;
  readSource(options: { token: string }): Promise<{ data: string; done: boolean }>;
  closeSource(options: { token: string }): Promise<void>;
  manageStatus(): Promise<ManageStatus>;
  requestManage(): Promise<ManageStatus>;
  trashSources(options: { uris: string[]; trashed: boolean }): Promise<{ changed: boolean; reason: string }>;
  notify(options: { text: string }): Promise<void>;
}
export const Native = registerPlugin<NativePlugin>('MathSliceMedia');
export interface ImportItem { name: string; read: () => Promise<File>; source?: SourceImage }
export const webImports = (files: File[]): ImportItem[] => files.map(file => ({ name: file.name, read: async () => file }));

export async function pickNative(): Promise<ImportItem[]> {
  const selected = await Native.pickImages();
  return selected.images.map(image => ({ name: image.name, source: { uri: image.uri, mediaUri: image.mediaUri, trashed: false }, read: () => readNative(image) }));
}
async function readNative(image: NativeImage): Promise<File> {
  if (image.size > 80 * 1024 * 1024) throw new Error('来源图片超过 80 MiB');
  const { token } = await Native.openSource({ uri: image.uri });
  const parts: Uint8Array<ArrayBuffer>[] = [];
  let length = 0;
  try {
    while (true) {
      const { data, done } = await Native.readSource({ token });
      const bytes = Uint8Array.from(atob(data), char => char.charCodeAt(0));
      length += bytes.length;
      if (length > 80 * 1024 * 1024) throw new Error('来源图片超过 80 MiB');
      if (bytes.length) parts.push(bytes);
      if (done) break;
    }
    return new File(parts, image.name, { type: image.mime });
  } finally { await Native.closeSource({ token }); }
}
export async function trashSource(source: SourceImage | undefined, trashed: boolean): Promise<{ changed: boolean; reason: string }> {
  if (!isAndroid() || !source?.mediaUri) return { changed: false, reason: '来源不支持系统回收，已保留来源文件' };
  const result = await Native.trashSources({ uris: [source.mediaUri], trashed });
  if (result.changed) source.trashed = trashed;
  return result;
}
