import { Zip, ZipPassThrough } from 'fflate';
import type { Cell, ExportSummary, ImageAsset, PageRecord } from '../model';
import { message, uid } from '../model';
import { outputName } from './names';
import { saveBlob } from '../platform/save';
import { isAndroid, Native } from '../platform/native';
import { crop, decode } from '../image/images';
import { pixelRect } from '../editor/geometry';
import { base64Chunk, CHUNK_BYTES } from '../platform/chunks';
import type { ExportItem } from '../model';

function nativeItems(record: PageRecord, targets: Cell[], page: number): Array<{ key: string; name: string; x: number; y: number; width: number; height: number }> {
  return targets.map(cell => {
    const rect = pixelRect(cell, record.width, record.height);
    if (!rect) throw new Error('裁切区域没有有效面积');
    return { key: cell.key, name: outputName(record.name, page, cell.row, cell.col), ...rect };
  });
}

export async function exportSingle(record: PageRecord, asset: ImageAsset, cell: Cell, page: number): Promise<ExportItem> {
  const name = outputName(record.name, page, cell.row, cell.col);
  if (isAndroid()) return (await exportNative(record, asset, [cell], page))[0]!;
  const source = await decode(asset.original);
  try {
    const receipt = await saveBlob(await crop(source, cell), name);
    return { key: cell.key, name: receipt.name, status: receipt.status };
  } finally { source.close(); }
}

async function exportNative(record: PageRecord, asset: ImageAsset, targets: Cell[], page: number): Promise<ExportItem[]> {
  const items = nativeItems(record, targets, page);
  const run = (source: { uri?: string; token?: string }) => Native.exportPage({ ...source, width: record.width, height: record.height, items });
  let response;
  if (record.source?.uri) {
    try { response = await run({ uri: record.source.uri }); }
    catch (error) {
      if (!/SOURCE_UNREADABLE/i.test(message(error))) throw error;
      console.warn('Native source is no longer readable; transferring the saved application copy', error);
    }
  }
  if (!response) {
    const { token } = await Native.beginUpload({ size: asset.original.size });
    try {
      for (let offset = 0; offset < asset.original.size; offset += CHUNK_BYTES) {
        await Native.appendUpload({ token, offset, data: await base64Chunk(asset.original.slice(offset, offset + CHUNK_BYTES)) });
      }
      response = await run({ token });
    } finally { await Native.closeUpload({ token }); }
  }
  const saved = new Map(response.items.filter(item => item.key).map(item => [item.key!, item]));
  return targets.map((cell, index) => {
    const fallbackName = items[index]!.name, item = saved.get(cell.key);
    if (!item) return { key: cell.key, name: fallbackName, status: 'failed', error: '原生导出未返回此区域的结果' };
    return item.error
      ? { key: cell.key, name: item.name || fallbackName, status: 'failed', error: item.error }
      : { key: cell.key, name: item.name || fallbackName, status: 'saved' };
  });
}

export async function exportBatch(record: PageRecord, asset: ImageAsset, targets: Cell[], page: number, progress: (done: number, total: number) => void): Promise<ExportSummary> {
  const result: ExportSummary = { at: Date.now(), revision: record.revision, items: [] };
  const native = isAndroid();
  if (native) {
    progress(0, targets.length);
    result.items = await exportNative(record, asset, targets, page);
    progress(result.items.length, targets.length);
    return result;
  }
  const chunks: Uint8Array<ArrayBuffer>[] = [];
  let zipError: Error | undefined;
  const zip = new Zip((error, data) => { if (error) zipError = error; else chunks.push(new Uint8Array(data)); });
  let totalBytes = 0;
  progress(0, targets.length);
  const source = await decode(asset.original);
  try {
    for (const cell of targets) {
      const name = outputName(record.name, page, cell.row, cell.col);
      try {
        const blob = await crop(source, cell);
        totalBytes += blob.size;
        if (totalBytes > 160 * 1024 * 1024) throw new Error('本次 ZIP 超过 160 MiB，请分批长按导出');
        const file = new ZipPassThrough(name);
        zip.add(file);
        file.push(new Uint8Array(await blob.arrayBuffer()), true);
        if (zipError) throw zipError;
        result.items.push({ key: cell.key, name, status: 'download-requested' });
      } catch (error) { result.items.push({ key: cell.key, name, status: 'failed', error: message(error) }); }
      progress(result.items.length, targets.length);
      await new Promise<void>(resolve => requestAnimationFrame(() => resolve()));
    }
    zip.end();
    if (zipError) throw zipError;
    if (result.items.some(item => item.status !== 'failed')) {
      const name = `${record.name.replace(/\.[^.]+$/, '').replace(/[<>:"/\\|?*\u0000-\u001f]/g, '_').slice(0, 70)}_p${page}_${uid().slice(0, 12)}.zip`;
      await saveBlob(new Blob(chunks, { type: 'application/zip' }), name);
    }
    return result;
  } finally { source.close(); }
}
