import { isAndroid, Native } from './native';
import { base64Chunk, CHUNK_BYTES } from './chunks';

export type SaveReceipt = { status: 'download-requested'; name: string } | { status: 'saved'; name: string; uri: string };

export async function saveBlob(blob: Blob, name: string): Promise<SaveReceipt> {
  if (isAndroid()) {
    const { token } = await Native.begin({ name, size: blob.size });
    try {
      for (let offset = 0; offset < blob.size; offset += CHUNK_BYTES) {
        await Native.append({ token, offset, data: await base64Chunk(blob.slice(offset, offset + CHUNK_BYTES)) });
      }
      const result = await Native.finish({ token });
      return { status: 'saved', ...result };
    } catch (error) {
      try { await Native.abort({ token }); } catch (cleanupError) { console.error('Native export cleanup failed', cleanupError); }
      throw error;
    }
  }
  const url = URL.createObjectURL(blob);
  const link = document.createElement('a');
  link.href = url;
  link.download = name;
  document.body.append(link);
  link.click();
  link.remove();
  // Keep the URL alive long enough for browsers that resolve downloads asynchronously.
  window.setTimeout(() => URL.revokeObjectURL(url), 60_000);
  return { status: 'download-requested', name };
}
