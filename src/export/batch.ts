import { Zip, ZipPassThrough } from 'fflate';
import type { Cell, ExportSummary, ImageAsset, PageRecord } from '../model';
import { message, uid } from '../model';
import { crop, decode } from '../image/images';
import { outputName } from './names';
import { saveBlob } from '../platform/save';
import { isAndroid } from '../platform/native';

export async function exportBatch(record: PageRecord, asset: ImageAsset, targets: Cell[], page: number, progress: (done: number, total: number) => void): Promise<ExportSummary> {
  const result: ExportSummary = { at: Date.now(), revision: record.revision, items: [] };
  const source = await decode(asset.original);
  const native = isAndroid();
  const chunks: Uint8Array<ArrayBuffer>[] = [];
  let zipError: Error | undefined;
  const zip = new Zip((error, data) => { if (error) zipError = error; else chunks.push(new Uint8Array(data)); });
  let totalBytes = 0;
  try {
    for (const cell of targets) {
      const name = outputName(record.name, page, cell.row, cell.col);
      try {
        const blob = await crop(source, cell);
        if (native) {
          const receipt = await saveBlob(blob, name);
          result.items.push({ key: cell.key, name: receipt.name, status: receipt.status });
          progress(result.items.length, targets.length);
          await new Promise<void>(resolve => requestAnimationFrame(() => resolve()));
          continue;
        }
        totalBytes += blob.size;
        if (totalBytes > 160 * 1024 * 1024) throw new Error('本次 ZIP 超过 160 MiB，请分批点按导出');
        const file = new ZipPassThrough(name);
        zip.add(file);
        file.push(new Uint8Array(await blob.arrayBuffer()), true);
        if (zipError) throw zipError;
        result.items.push({ key: cell.key, name, status: 'download-requested' });
      } catch (error) { result.items.push({ key: cell.key, name, status: 'failed', error: message(error) }); }
      progress(result.items.length, targets.length);
      await new Promise<void>(resolve => requestAnimationFrame(() => resolve()));
    }
    if (native) return result;
    zip.end();
    if (zipError) throw zipError;
    if (result.items.some(item => item.status !== 'failed')) {
      const name = `${record.name.replace(/\.[^.]+$/, '').replace(/[<>:"/\\|?*\u0000-\u001f]/g, '_').slice(0, 70)}_p${page}_${uid().slice(0, 12)}.zip`;
      await saveBlob(new Blob(chunks, { type: 'application/zip' }), name);
    }
    return result;
  } finally { source.close(); }
}
