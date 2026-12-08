import type { ImageAsset, PageRecord } from '../model';
import { cropBounds, minGap, pixelRect, validateLines } from '../editor/geometry';

export interface TrashRecord { id: string; record: PageRecord; trashedAt: number }
interface StoredAsset { id: string; original: Blob; preview: Blob }
interface StoredThumb { id: string; blob: Blob }

export function validPage(value: unknown): value is PageRecord {
  if (typeof value !== 'object' || value === null) return false;
  const record = value as Partial<PageRecord>;
  const basic = typeof record.id === 'string' && !!record.id && typeof record.name === 'string' && Number.isInteger(record.width) && Number.isInteger(record.height) && record.width! > 0 && record.height! > 0 && Number.isFinite(record.createdAt) && Number.isFinite(record.order) && Number.isInteger(record.revision) && record.revision! >= 0 && !!record.edit && Array.isArray(record.edit.horizontal) && Array.isArray(record.edit.vertical) && Array.isArray(record.edit.excluded) && record.edit.excluded.every(key => typeof key === 'string') && validateLines(record.edit.horizontal, record.height!) && validateLines(record.edit.vertical, record.width!);
  if (!basic || !record.edit) return false;
  const bounds = cropBounds(record.edit), rect = pixelRect(bounds, record.width!, record.height!);
  return !!rect && record.edit.horizontal.every(line => line.position - bounds.top >= minGap(record.height!) - 1e-9 && bounds.bottom - line.position >= minGap(record.height!) - 1e-9) && record.edit.vertical.every(line => line.position - bounds.left >= minGap(record.width!) - 1e-9 && bounds.right - line.position >= minGap(record.width!) - 1e-9);
}

function transact<T>(db: IDBDatabase, stores: string[], mode: IDBTransactionMode, action: (tx: IDBTransaction) => IDBRequest<T>): Promise<T> {
  return new Promise((resolve, reject) => {
    const tx = db.transaction(stores, mode);
    let result: T;
    tx.oncomplete = () => resolve(result);
    tx.onerror = () => reject(tx.error ?? new Error('本地数据库事务失败'));
    tx.onabort = () => reject(tx.error ?? new Error('本地数据库事务中断'));
    try { const request = action(tx); request.onsuccess = () => { result = request.result; }; }
    catch (error) { tx.abort(); reject(error); }
  });
}

export class Database {
  private constructor(private db: IDBDatabase) {}
  static open(): Promise<Database> {
    return new Promise((resolve, reject) => {
      const request = indexedDB.open('mathslice', 1);
      let blocked = false;
      request.onupgradeneeded = () => {
        const db = request.result;
        for (const name of ['pages', 'assets', 'thumbs', 'trash', 'meta']) if (!db.objectStoreNames.contains(name)) db.createObjectStore(name, { keyPath: 'id' });
      };
      request.onerror = () => reject(request.error ?? new Error('无法打开本地数据库'));
      request.onblocked = () => { blocked = true; reject(new Error('数据库升级被其他标签页阻止，请关闭旧标签页后重试')); };
      request.onsuccess = () => {
        if (blocked) { request.result.close(); return; }
        request.result.onversionchange = () => { request.result.close(); window.dispatchEvent(new Event('mathslice:database-upgrade')); };
        resolve(new Database(request.result));
      };
    });
  }
  async pages(): Promise<PageRecord[]> {
    const values: unknown[] = await transact(this.db, ['pages'], 'readonly', tx => tx.objectStore('pages').getAll());
    const valid = values.filter(validPage);
    if (valid.length !== values.length) throw new Error('存在无法读取的项目数据，已保留数据库；请勿清理网站数据');
    return valid.sort((a, b) => a.order - b.order || a.createdAt - b.createdAt);
  }
  async asset(id: string): Promise<ImageAsset> {
    const asset: StoredAsset | undefined = await transact(this.db, ['assets'], 'readonly', tx => tx.objectStore('assets').get(id));
    const thumbnail = await this.thumbnail(id);
    if (!asset || !(asset.original instanceof Blob) || !(asset.preview instanceof Blob)) throw new Error('原始图片数据缺失，未修改项目');
    return { original: asset.original, preview: asset.preview, thumbnail };
  }
  async thumbnail(id: string): Promise<Blob> {
    const thumb: StoredThumb | undefined = await transact(this.db, ['thumbs'], 'readonly', tx => tx.objectStore('thumbs').get(id));
    if (!thumb || !(thumb.blob instanceof Blob)) throw new Error('缩略图数据缺失');
    return thumb.blob;
  }
  async insert(record: PageRecord, asset: ImageAsset): Promise<void> {
    await transact(this.db, ['pages', 'assets', 'thumbs'], 'readwrite', tx => {
      tx.objectStore('assets').add({ id: record.id, original: asset.original, preview: asset.preview } satisfies StoredAsset);
      tx.objectStore('thumbs').add({ id: record.id, blob: asset.thumbnail } satisfies StoredThumb);
      return tx.objectStore('pages').add(record);
    });
  }
  async save(record: PageRecord): Promise<void> {
    await new Promise<void>((resolve, reject) => {
      const tx = this.db.transaction(['pages'], 'readwrite');
      tx.oncomplete = () => resolve(); tx.onabort = tx.onerror = () => reject(tx.error ?? new Error('编辑保存失败'));
      const store = tx.objectStore('pages'), request = store.get(record.id);
      request.onsuccess = () => {
        try {
          const existing: unknown = request.result;
          if (!validPage(existing)) { tx.abort(); return; }
          if (existing.revision <= record.revision) store.put(record);
        } catch (error) { tx.abort(); reject(error); }
      };
    });
  }
  async lastPage(id?: string): Promise<string | undefined> {
    if (id !== undefined) {
      await transact(this.db, ['meta'], 'readwrite', tx => tx.objectStore('meta').put({ id: 'lastPage', value: id }));
      return id;
    }
    const result: { id: string; value?: unknown } | undefined = await transact(this.db, ['meta'], 'readonly', tx => tx.objectStore('meta').get('lastPage'));
    return typeof result?.value === 'string' ? result.value : undefined;
  }
  async trash(): Promise<TrashRecord[]> {
    const values: TrashRecord[] = await transact(this.db, ['trash'], 'readonly', tx => tx.objectStore('trash').getAll());
    if (!values.every(value => value.id === value.record?.id && validPage(value.record) && Number.isFinite(value.trashedAt))) throw new Error('回收站数据无法完整读取，原始数据已保留');
    return values.sort((a, b) => b.trashedAt - a.trashedAt);
  }
  async archive(record: PageRecord): Promise<void> {
    await transact(this.db, ['pages', 'trash'], 'readwrite', tx => {
      tx.objectStore('trash').add({ id: record.id, record, trashedAt: Date.now() } satisfies TrashRecord);
      return tx.objectStore('pages').delete(record.id);
    });
  }
  async restore(records: TrashRecord[]): Promise<void> {
    if (!records.length) return;
    await transact(this.db, ['pages', 'trash'], 'readwrite', tx => {
      for (const item of records) { tx.objectStore('pages').add(item.record); tx.objectStore('trash').delete(item.id); }
      return tx.objectStore('trash').count();
    });
  }
  async destroy(ids: string[]): Promise<void> {
    if (!ids.length) return;
    await new Promise<void>((resolve, reject) => {
      const tx = this.db.transaction(['pages', 'trash', 'assets', 'thumbs'], 'readwrite');
      tx.oncomplete = () => resolve(); tx.onabort = tx.onerror = () => reject(tx.error ?? new Error('彻底删除失败'));
      for (const id of ids) {
        const request = tx.objectStore('trash').get(id);
        request.onsuccess = () => {
          if (!request.result) { tx.abort(); return; }
          const active = tx.objectStore('pages').get(id);
          active.onsuccess = () => {
            if (active.result) { tx.abort(); return; }
            tx.objectStore('trash').delete(id); tx.objectStore('assets').delete(id); tx.objectStore('thumbs').delete(id);
          };
        };
      }
    });
  }
}
