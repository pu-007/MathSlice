import { Capacitor, registerPlugin } from '@capacitor/core';
import type { PixelRect, SourceImage } from '../model';

export const isAndroid = (): boolean => Capacitor.isNativePlatform() && Capacitor.getPlatform() === 'android';
export interface NativeImage { uri: string; mediaUri: string | null; name: string; mime: string; size: number }
export interface ManageStatus { supported: boolean; granted: boolean; photos: boolean; manage: boolean; reason: string }
export interface TrashResult { changed: boolean; reason: string; cancelled?: boolean; uris?: string[] }
export interface NativeExportItem { key: string; name: string; rect: PixelRect }
export interface NativeExportResult { key: string; name: string; status: 'saved' | 'failed'; uri?: string; error?: string }
interface NativePlugin {
  begin(options: { name: string; size: number }): Promise<{ token: string }>;
  append(options: { token: string; data: string; offset: number }): Promise<void>;
  finish(options: { token: string }): Promise<{ name: string; uri: string }>;
  abort(options: { token: string }): Promise<void>;
  beginUpload(options: { size: number }): Promise<{ token: string }>;
  appendUpload(options: { token: string; data: string; offset: number }): Promise<void>;
  closeUpload(options: { token: string }): Promise<void>;
  exportPage(options: { uri?: string; token?: string; width: number; height: number; items: Array<{ key: string; name: string; x: number; y: number; width: number; height: number }> }): Promise<{ items: Array<{ key?: string; name: string; uri?: string; error?: string }> }>;
  pickImages(): Promise<{ images: NativeImage[] }>;
  openSource(options: { uri: string }): Promise<{ token: string }>;
  readSource(options: { token: string }): Promise<{ data: string; done: boolean }>;
  closeSource(options: { token: string }): Promise<void>;
  manageStatus(): Promise<ManageStatus>;
  requestManage(): Promise<ManageStatus>;
  trashSources(options: { uris: string[]; trashed: boolean; allowPrompt?: boolean }): Promise<TrashResult>;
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
export async function trashSource(source: SourceImage | undefined, trashed: boolean, allowPrompt = false): Promise<TrashResult> {
  if (!isAndroid() || !source) return { changed: false, reason: '来源不支持系统回收，已保留来源文件' };
  const result = await Native.trashSources({ uris: [source.mediaUri ?? source.uri], trashed, allowPrompt });
  if (result.changed) { source.trashed = trashed; source.mediaUri = result.uris?.[0] ?? source.mediaUri; }
  return result;
}
