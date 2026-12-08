import type { Database, TrashRecord } from '../storage/database';
import { message } from '../model';
import { closeModal, dialog } from '../ui/dialog';
import { element, toast } from '../ui/shell';
import { isAndroid, Native } from '../platform/native';

export async function showTrash(database: Database, restored: (records: TrashRecord[]) => Promise<void>): Promise<void> {
  const urls: string[] = [];
  const release = (): void => { urls.forEach(url => URL.revokeObjectURL(url)); urls.length = 0; };
  try {
    const records = await database.trash();
    dialog('回收站', '<p>保留原始图片、裁边、切线和忽略状态。恢复后可继续编辑；仅“彻底删除”会清理应用内副本。</p><div id="trash-list"></div><button id="restore-all" class="button secondary">恢复全部</button><button id="empty-trash" class="button danger">清空回收站</button>');
    const list = element('trash-list');
    if (!records.length) { const text = document.createElement('p'); text.textContent = '回收站是空的。'; list.append(text); }
    const restore = async (items: TrashRecord[]): Promise<void> => {
      list.querySelectorAll('button').forEach(button => { button.disabled = true; });
      try {
        const sourceItems = items.filter(item => item.record.source?.trashed && (item.record.source.mediaUri || item.record.source.uri));
        if (isAndroid() && sourceItems.length) {
          const result = await Native.trashSources({ uris: sourceItems.map(item => item.record.source!.mediaUri ?? item.record.source!.uri), trashed: false, allowPrompt: true });
          if (result.changed) sourceItems.forEach((item, index) => { item.record.source!.trashed = false; item.record.source!.mediaUri = result.uris?.[index] ?? item.record.source!.mediaUri; });
          else toast(`应用副本仍可恢复；系统来源未恢复：${result.reason}`, true);
        }
        await database.restore(items); await restored(items); release(); toast(`已恢复 ${items.length} 张图片和完整编辑状态`); await showTrash(database, restored);
      }
      catch (error) { toast(`恢复失败：${message(error)}`, true); list.querySelectorAll('button').forEach(button => { button.disabled = false; }); }
    };
    const destroy = (items: TrashRecord[]): void => {
      release();
      dialog('彻底删除应用内副本？', '<p>原始图片和编辑状态将无法从本应用恢复。不会删除扫描软件或系统相册里的来源文件。</p><button id="confirm-delete" class="button danger">确认彻底删除</button><button id="cancel-delete" class="button secondary">取消</button>');
      element('cancel-delete').addEventListener('click', () => { void showTrash(database, restored); });
      element('confirm-delete').addEventListener('click', async () => {
        element<HTMLButtonElement>('confirm-delete').disabled = true;
        try { await database.destroy(items.map(item => item.id)); toast(`已彻底删除 ${items.length} 张应用内图片`); await showTrash(database, restored); }
        catch (error) { toast(`删除失败：${message(error)}`, true); element<HTMLButtonElement>('confirm-delete').disabled = false; }
      });
    };
    element<HTMLButtonElement>('restore-all').disabled = !records.length;
    element<HTMLButtonElement>('empty-trash').disabled = !records.length;
    element('restore-all').addEventListener('click', () => { void restore(records); });
    element('empty-trash').addEventListener('click', () => destroy(records));
    for (const item of records) {
      const row = document.createElement('div'); row.className = 'trash-item';
      const img = document.createElement('img'); img.alt = '';
      try { const url = URL.createObjectURL(await database.thumbnail(item.id)); urls.push(url); img.src = url; }
      catch (error) { img.alt = '预览不可用'; toast(message(error), true); }
      const detail = document.createElement('div'); detail.className = 'trash-item-main';
      const title = document.createElement('strong'); title.textContent = item.record.name;
      const description = document.createElement('small'); description.textContent = `${item.record.width}×${item.record.height} · ${item.record.source?.trashed ? '来源已系统回收' : new Date(item.trashedAt).toLocaleDateString()}`;
      detail.append(title, description);
      const actions = document.createElement('div'); actions.className = 'trash-actions';
      const restoreButton = document.createElement('button'); restoreButton.textContent = '恢复'; restoreButton.addEventListener('click', () => { void restore([item]); });
      const deleteButton = document.createElement('button'); deleteButton.textContent = '彻底删除'; deleteButton.addEventListener('click', () => destroy([item]));
      actions.append(restoreButton, deleteButton); row.append(img, detail, actions); list.append(row);
    }
    const root = element('dialog-root');
    const observer = new MutationObserver(() => { if (!root.contains(list)) { release(); observer.disconnect(); } });
    observer.observe(root, { childList: true });
  } catch (error) { release(); closeModal(); toast(`回收站读取失败：${message(error)}`, true); }
}
