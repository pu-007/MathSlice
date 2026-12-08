import { History } from '../editor/history';
import type { PageRecord } from '../model';

export interface QueueEntry { record: PageRecord; history: History; thumbnailUrl: string }
export class ImageQueue {
  entries: QueueEntry[] = [];
  index = -1;
  get current(): QueueEntry | undefined { return this.entries[this.index]; }
  add(record: PageRecord, thumbnail: Blob): QueueEntry {
    const entry = { record, history: new History(record.edit), thumbnailUrl: URL.createObjectURL(thumbnail) };
    this.entries.push(entry);
    return entry;
  }
  remove(id: string): QueueEntry | undefined {
    const index = this.entries.findIndex(entry => entry.record.id === id);
    if (index < 0) return undefined;
    const entry = this.entries.splice(index, 1)[0]!;
    URL.revokeObjectURL(entry.thumbnailUrl);
    this.index = Math.min(this.index, this.entries.length - 1);
    return entry;
  }
}

export async function fingerprint(file: Blob): Promise<string> {
  if (!crypto.subtle) return `weak:${file.size}:${await fallbackFingerprint(file)}`;
  const hash = await crypto.subtle.digest('SHA-256', await file.arrayBuffer());
  return Array.from(new Uint8Array(hash), byte => byte.toString(16).padStart(2, '0')).join('');
}
async function fallbackFingerprint(file: Blob): Promise<string> {
  // Non-secure origins still compare every byte; this is duplicate detection, not a security primitive.
  let a = 2166136261, b = 5381;
  for (let offset = 0; offset < file.size; offset += 1024 * 1024) {
    for (const byte of new Uint8Array(await file.slice(offset, offset + 1024 * 1024).arrayBuffer())) { a = Math.imul(a ^ byte, 16777619); b = Math.imul(b, 33) ^ byte; }
  }
  return `${a >>> 0}:${b >>> 0}`;
}
