import './style.css';
import { cloneEdit, uid, message } from './model';
import type { Axis, Cell, EditState, LoadedPage, PageRecord } from './model';
import { CanvasEditor } from './editor/canvas';
import type { Selection } from './editor/canvas';
import { addLine, applyCrop, cells, cropBounds, equalLines, minGap, pixelRect, removeLine, toggleCell, validateLines } from './editor/geometry';
import { crop, decode, importImage } from './image/images';
import { outputName } from './export/names';
import { exportBatch, exportSingle } from './export/batch';
import { saveBlob } from './platform/save';
import { ImageQueue, fingerprint } from './queue/queue';
import { defaults, readSettings, writeSettings } from './settings/settings';
import type { Settings } from './settings/settings';
import { busy, element, mount, toast } from './ui/shell';
import { closeModal, dialog } from './ui/dialog';
import { Database } from './storage/database';
import type { TrashRecord } from './storage/database';
import { showTrash } from './trash/panel';
import { isAndroid, Native, pickNative, trashSource, webImports } from './platform/native';
import type { ImportItem } from './platform/native';
import { quickCrop } from './image/quick-crop';

mount();
const queue = new ImageQueue();
let current: LoadedPage | undefined;
let working = true;
let database: Database | undefined;
let pendingSave: Promise<void> = Promise.resolve();
const dirty = new Map<string, PageRecord>();
let settings: Settings = { ...defaults };
try { settings = readSettings(); } catch (error) { toast(`设置读取失败，使用默认值：${message(error)}`, true); }
const input = element<HTMLInputElement>('file-input');
input.multiple = true;
for (const id of ['settings', 'copy', 'export-all', 'trash', 'archive']) element(id).hidden = false;

const editor = new CanvasEditor(element<HTMLCanvasElement>('canvas'), {
  edit: commit,
  cell: cell => { if (current) commit(toggleCell(current.record.edit, cell.key)); },
  export: cell => { void exportCell(cell); },
  select: selection => { element<HTMLButtonElement>('delete-line').disabled = !selection || working; },
  remove: selection => remove(selection),
  swipe: direction => { void switchPage(queue.index + direction); },
});

function render(): void {
  const loaded = !!current, entry = queue.current;
  for (const id of ['canvas', 'toolbar', 'editor-heading', 'queue-bar']) element(id).hidden = !loaded;
  element('empty').hidden = loaded;
  document.querySelector('.workspace')!.classList.toggle('editing', loaded);
  element<HTMLButtonElement>('undo').disabled = working || !entry?.history.canUndo;
  element<HTMLButtonElement>('redo').disabled = working || !entry?.history.canRedo;
  element<HTMLButtonElement>('copy').disabled = working || queue.index < 1;
  element<HTMLButtonElement>('prev').disabled = working || queue.index < 1;
  element<HTMLButtonElement>('next').disabled = working || queue.index >= queue.entries.length - 1;
  element<HTMLButtonElement>('delete-line').disabled = working || !editor.selected;
  for (const id of ['import', 'empty-import', 'add-row', 'add-col', 'quick-crop']) element<HTMLButtonElement>(id).disabled = working;
  element<HTMLButtonElement>('archive').disabled = working;
  element('page-number').textContent = `${queue.index + 1} / ${queue.entries.length}`;
  if (current) {
    element('image-name').textContent = current.record.name;
    const all = cells(current.record.edit), count = all.filter(cell => !cell.excluded).length;
    const crop = pixelRect(cropBounds(current.record.edit), current.record.width, current.record.height)!;
    element('image-info').textContent = `${current.record.width} × ${current.record.height}${current.record.edit.crop ? ` · 裁边 ${crop.width}×${crop.height}` : ''} · ${count} 个有效区域`;
    element('valid-count').textContent = String(count);
    element<HTMLButtonElement>('export-all').disabled = working || count === 0;
    element('hint').textContent = '拖线调整 · 双击删线 · 单击忽略/恢复 · 长按导出 · 滑动切页';
    element('results').hidden = !current.record.lastExport;
  }
  const list = element('thumbnails');
  if (list.children.length !== queue.entries.length || [...list.children].some((child, index) => (child as HTMLElement).dataset.id !== queue.entries[index]?.record.id)) {
    list.replaceChildren(...queue.entries.map((item, index) => {
      const button = document.createElement('button');
      button.className = 'thumbnail'; button.dataset.id = item.record.id;
      button.title = `${index + 1}. ${item.record.name}`;
      button.setAttribute('aria-label', `第 ${index + 1} 张：${item.record.name}`);
      const img = document.createElement('img'); img.src = item.thumbnailUrl; img.alt = ''; img.loading = 'lazy';
      const number = document.createElement('span'); number.textContent = String(index + 1);
      button.append(img, number);
      button.addEventListener('click', () => { void switchPage(index); });
      return button;
    }));
  }
  [...list.children].forEach((child, index) => {
    const button = child as HTMLButtonElement, item = queue.entries[index]!;
    button.setAttribute('aria-current', index === queue.index ? 'page' : 'false');
    button.disabled = working;
    const result = item.record.lastExport;
    button.classList.toggle('done', !!result && result.revision === item.record.revision && result.items.length === cells(item.record.edit).filter(cell => !cell.excluded).length && result.items.every(value => value.status !== 'failed'));
  });
  editor.requestDraw();
}
function commit(edit: EditState): void {
  if (!current || working || !queue.current) { if (current) editor.setEdit(current.record.edit); return; }
  if (queue.current.history.commit(edit)) current.record.revision++;
  current.record.edit = edit;
  editor.setEdit(edit);
  changed(current.record);
  render();
}
function updateSaveState(): void {
  element('save-state').textContent = dirty.size ? '尚未保存 · 点此重试' : database ? '已保存在本机' : '本地存储不可用';
  element('save-state').classList.toggle('unsaved', dirty.size > 0);
}
function changed(record: PageRecord): void {
  const snapshot = structuredClone(record);
  dirty.set(record.id, snapshot);
  element('save-state').textContent = '正在保存…';
  pendingSave = pendingSave.then(async () => {
    if (!database) throw new Error('本地数据库尚未准备好');
    await database.save(snapshot);
    if (dirty.get(record.id) === snapshot) dirty.delete(record.id);
    updateSaveState();
  }).catch(error => { updateSaveState(); toast(`编辑尚未保存，请保留页面并重试：${message(error)}`, true); });
}
async function flush(): Promise<void> {
  await pendingSave;
  if (!database) throw new Error('本地存储不可用，请重新打开应用');
  for (const [id, snapshot] of dirty) {
    await database.save(snapshot);
    if (dirty.get(id) === snapshot) dirty.delete(id);
  }
  updateSaveState();
}
function remove(selection?: Selection): void { if (current && selection) commit(removeLine(current.record.edit, selection.axis, selection.id)); }
function add(axis: Axis): void {
  if (!current) return;
  try { commit(addLine(current.record.edit, axis, axis === 'horizontal' ? current.record.height : current.record.width)); } catch (error) { toast(message(error), true); }
}
async function switchPage(index: number, internal = false): Promise<void> {
  if ((!internal && working) || index < 0 || index >= queue.entries.length || (index === queue.index && current)) return;
  if (!internal) { working = true; busy('正在切换图片…'); render(); }
  try {
    const entry = queue.entries[index]!;
    await flush();
    const asset = await database!.asset(entry.record.id);
    const preview = await decode(asset.preview);
    current?.preview.close();
    queue.index = index;
    current = { record: entry.record, asset, preview };
    editor.show(current);
    await database!.lastPage(entry.record.id);
    element('thumbnails').children[index]?.scrollIntoView({ block: 'nearest', inline: 'nearest' });
  } catch (error) { toast(`切换失败：${message(error)}`, true); }
  finally { if (!internal) { working = false; busy(); } render(); }
}
async function load(items: ImportItem[]): Promise<void> {
  if (working || !items.length) return;
  working = true; render();
  let added = 0, skipped = 0, failed = 0;
  for (let index = 0; index < items.length; index++) {
    const item = items[index]!;
    busy(`正在导入 ${index + 1} / ${items.length}：${item.name}`);
    try {
      if (!database) throw new Error('本地数据库不可用，请重新打开页面后导入');
      const file = await item.read();
      if (file.size > 80 * 1024 * 1024) throw new Error('文件超过 80 MiB');
      const hash = await fingerprint(file);
      if (queue.entries.some(entry => entry.record.fingerprint === hash)) { skipped++; continue; }
      const trashedDuplicate = (await database.trash()).find(item => item.record.fingerprint === hash);
      if (trashedDuplicate) { skipped++; toast(`${file.name} 已在回收站，可以直接恢复`); continue; }
      const image = await importImage(file);
      const record: PageRecord = { id: uid(), name: file.name, width: image.width, height: image.height, createdAt: Date.now(), order: Math.max(-1, ...queue.entries.map(entry => entry.record.order)) + 1, revision: 0, fingerprint: hash, edit: { horizontal: equalLines(settings.defaultRows, image.height), vertical: [], excluded: [] } };
      if (item.source) record.source = item.source;
      try { await database.insert(record, image.asset); queue.add(record, image.asset.thumbnail); }
      finally { image.preview.close(); }
      added++;
    } catch (error) { failed++; toast(`${item.name}：${message(error)}`, true); }
  }
  if (added && !current) await switchPage(0, true);
  working = false; busy(); input.value = ''; render();
  toast(`已导入 ${added} 张${skipped ? `，跳过 ${skipped} 张重复图片` : ''}${failed ? `，${failed} 张失败` : ''}`);
}
async function exportCell(cell: Cell): Promise<void> {
  if (!current || working) return;
  if (cell.excluded) { toast('这个区域已忽略，单击可恢复后再导出'); return; }
  working = true; render(); busy('正在按原始尺寸导出…');
  try {
    const item = await exportSingle(current.record, current.asset, cell, queue.index + 1);
    current.record.lastExport = { at: Date.now(), revision: current.record.revision, items: [item] };
    changed(current.record);
    if (item.status === 'failed') toast(`导出失败：${item.error ?? '未知错误'}`, true);
    else if (item.status === 'saved') await Native.notify({ text: '题目已保存到 Pictures/MathSlice' });
    else toast('已发起题目图片下载');
  } catch (error) { toast(`导出失败：${message(error)}`, true); }
  finally { working = false; busy(); render(); }
}
async function batch(retry = false): Promise<void> {
  if (!current || working) return;
  let targets = cells(current.record.edit).filter(cell => !cell.excluded);
  if (retry) {
    const last = current.record.lastExport;
    if (last?.revision !== current.record.revision) { toast('切线已改变，请重新导出本页'); return; }
    targets = targets.filter(cell => last.items.some(item => item.key === cell.key && item.status === 'failed'));
  }
  if (!targets.length) { toast('没有可导出的有效区域'); return; }
  working = true; render(); closeModal(); busy('准备导出…');
  let autoRecycle = false;
  try {
    const summary = await exportBatch(current.record, current.asset, targets, queue.index + 1, (done, total) => busy(`正在导出 ${done} / ${total}…`));
    if (retry && current.record.lastExport) {
      const keys = new Set(summary.items.map(item => item.key));
      summary.items = [...current.record.lastExport.items.filter(item => !keys.has(item.key)), ...summary.items];
    }
    current.record.lastExport = summary; changed(current.record);
    const failed = summary.items.filter(item => item.status === 'failed').length;
    const succeeded = summary.items.length - failed;
    if (!succeeded) toast('本次导出全部失败，可在导出记录中查看原因和重试', true);
    else if (isAndroid()) {
      await Native.notify({ text: `已保存 ${succeeded} 个题目到相册${failed ? `，${failed} 个失败` : ''}` });
      if (failed) toast(`${failed} 个区域保存失败，可在导出记录中重试`, true);
      autoRecycle = settings.autoTrash && failed === 0 && summary.items.length === cells(current.record.edit).filter(cell => !cell.excluded).length && summary.items.every(item => item.status === 'saved');
    } else toast(`已发起 ZIP 下载，包含 ${succeeded} 个区域${failed ? `；${failed} 个失败，可在导出记录中重试` : ''}`, failed > 0);
  } catch (error) { toast(`批量导出失败：${message(error)}`, true); }
  finally { working = false; busy(); render(); }
  if (autoRecycle) await archive(false);
}
function showPermissionIntro(): void {
  if (!isAndroid() || settings.permissionIntroSeen) return;
  dialog('关于照片权限', '<p>MathSlice 只在本机处理你选中的作业图片。导入使用 Android 系统选图，不会扫描或上传相册。可选的照片管理权限用于把来源照片移入系统回收站；未授权时，来源会保留，仍可使用应用内回收站。</p><p>是否授权由你决定，也可以先跳过，之后在设置中再申请。</p><button id="permission-authorize" class="button primary">继续并申请权限</button><button id="permission-skip" class="button secondary">暂时跳过</button>');
  const finish = (): void => {
    settings = { ...settings, permissionIntroSeen: true };
    try { writeSettings(settings); } catch (error) { toast(`权限说明设置未保存：${message(error)}`, true); }
    closeModal();
  };
  element('permission-skip').addEventListener('click', finish);
  element('permission-authorize').addEventListener('click', async () => {
    finish();
    try {
      const result = await Native.requestManage();
      toast(result.granted ? '媒体管理已授权；也可随时在系统设置中撤销' : result.reason, !result.granted);
    } catch (error) { toast(`权限未完成：${message(error)}`, true); }
  });
}

function showSettings(): void {
  dialog('切题设置', `<p>数量指切线条数。3 条横线会得到 4 行；设置仅影响新导入的图片。</p><form id="settings-form"><label class="setting-row">默认横线条数<input id="default-rows" type="number" min="0" max="32" step="1" required></label><label class="setting-row">默认竖线条数<input id="default-cols" type="number" min="0" max="32" step="1" required></label><label class="setting-row" id="auto-trash-row">全部保存后自动回收来源原图<input id="auto-trash" type="checkbox"></label><p id="auto-trash-note"></p><button type="submit" class="button primary">保存设置</button></form><div id="native-permissions" hidden><p id="media-status">正在检查媒体管理授权…</p><button id="authorize-media" class="button secondary">授权媒体管理，免逐张确认</button></div><p id="storage-info">正在读取本地空间…</p><button id="persist-storage" class="button secondary">申请保留本地数据</button><p>原图和编辑状态保存在本机。清理网站数据或卸载应用会丢失项目。回收站占用空间，彻底删除后释放。</p>`);
  element<HTMLInputElement>('default-rows').value = String(settings.defaultRows);
  element<HTMLInputElement>('default-cols').value = String(settings.defaultCols);
  element('default-cols').closest('label')!.hidden = true;
  element<HTMLInputElement>('auto-trash').checked = settings.autoTrash;
  element<HTMLInputElement>('auto-trash').disabled = !isAndroid();
  element('auto-trash-note').textContent = isAndroid() ? '默认关闭。仅本页全部保留区域保存成功后执行。已获媒体管理授权时优先系统回收；否则保留来源，只回收应用内副本。' : '浏览器无法确认下载落盘或管理系统来源图片，自动回收仅 Android App 可用。';
  element('native-permissions').hidden = !isAndroid();
  if (isAndroid()) {
    void Native.manageStatus().then(result => { const target = document.getElementById('media-status'); if (target) target.textContent = result.reason; }).catch(error => toast(message(error), true));
    element('authorize-media').addEventListener('click', async () => {
      try { const result = await Native.requestManage(); element('media-status').textContent = result.reason; toast(result.granted ? '已授权媒体管理，系统回收不再逐张确认' : result.reason); }
      catch (error) { toast(`授权未完成：${message(error)}`, true); }
    });
  }
  element('settings-form').addEventListener('submit', event => {
    event.preventDefault();
    const defaultRows = Number(element<HTMLInputElement>('default-rows').value), defaultCols = 0;
    if (![defaultRows, defaultCols].every(value => Number.isInteger(value) && value >= 0 && value <= 32)) { toast('切线数量须为 0–32 的整数', true); return; }
    const next = { ...settings, defaultRows, defaultCols, autoTrash: element<HTMLInputElement>('auto-trash').checked };
    try { writeSettings(next); settings = next; closeModal(); toast('设置已保存'); } catch (error) { toast(`设置保存失败：${message(error)}`, true); }
  });
  void storageInfo();
  element('persist-storage').addEventListener('click', async () => {
    try { const retained = await navigator.storage?.persist?.(); toast(retained ? '已获准持久化存储；清理网站数据仍会删除项目' : '浏览器尚未批准持久化，请保留扫描来源'); await storageInfo(); }
    catch (error) { toast(`持久化申请失败：${message(error)}`, true); }
  });
}
async function storageInfo(): Promise<void> {
  try {
    const estimate = await navigator.storage?.estimate?.(), persisted = await navigator.storage?.persisted?.();
    const target = document.getElementById('storage-info');
    if (target) target.textContent = estimate ? `网站已用 ${((estimate.usage ?? 0) / 1048576).toFixed(1)} MiB / 额度 ${((estimate.quota ?? 0) / 1073741824).toFixed(1)} GiB · ${persisted ? '已获持久化' : '未获持久化'}` : '当前环境不提供存储容量信息';
  } catch (error) { const target = document.getElementById('storage-info'); if (target) target.textContent = `空间信息不可用：${message(error)}`; }
}
function showResults(): void {
  const last = current?.record.lastExport;
  if (!last) return;
  const content = dialog('本页导出记录', `<p>${isAndroid() ? '显示原生相册保存结果。失败区域可以单独重试。' : '浏览器下载请求无法确认最终落盘。若下载被拦截，可重新导出。'}</p><div id="export-items"></div><button id="retry-export" class="button primary">重试失败区域</button>`);
  const list = content.querySelector('#export-items')!;
  for (const item of last.items) {
    const row = document.createElement('p'); row.textContent = `${item.status === 'failed' ? '失败' : item.status === 'saved' ? '已保存' : '已发起下载'} · ${item.name}${item.error ? `：${item.error}` : ''}`; row.style.overflowWrap = 'anywhere'; list.append(row);
  }
  element<HTMLButtonElement>('retry-export').disabled = !last.items.some(item => item.status === 'failed') || working;
  element('retry-export').addEventListener('click', () => { void batch(true); });
}
async function chooseImport(): Promise<void> {
  if (working) return;
  if (!isAndroid()) { input.click(); return; }
  working = true; render();
  try { const items = await pickNative(); working = false; await load(items); }
  catch (error) { toast(`选图失败：${message(error)}`, true); }
  finally { working = false; render(); }
}
element('import').addEventListener('click', () => { void chooseImport(); });
element('empty-import').addEventListener('click', () => { void chooseImport(); });
input.addEventListener('change', () => { void load(webImports([...(input.files ?? [])])); });
element('add-row').addEventListener('click', () => add('horizontal'));
element('add-col').addEventListener('click', () => add('vertical'));
element('quick-crop').addEventListener('click', () => {
  if (!current || working) return;
  quickCrop(current, bounds => {
    if (!current) return;
    try { commit(applyCrop(current.record.edit, bounds, current.record.width, current.record.height)); toast('裁边已应用，原图保留；可撤销恢复'); }
    catch (error) { toast(message(error), true); }
  });
});
element('delete-line').addEventListener('click', () => remove(editor.selected));
element('prev').addEventListener('click', () => { void switchPage(queue.index - 1); });
element('next').addEventListener('click', () => { void switchPage(queue.index + 1); });
element('page-number').setAttribute('role', 'button');
element('page-number').tabIndex = 0;
element('page-number').setAttribute('aria-label', '跳转到指定图片');
function jumpDialog(): void {
  if (working) return;
  dialog('跳转图片', '<form id="jump-form"><label class="setting-row">图片页码<input id="jump-page" type="number" min="1" step="1" required></label><button type="submit" class="button primary">跳转</button></form>');
  const target = element<HTMLInputElement>('jump-page'); target.max = String(queue.entries.length); target.value = String(queue.index + 1); target.focus(); target.select();
  element('jump-form').addEventListener('submit', event => { event.preventDefault(); const index = Number(target.value) - 1; if (Number.isInteger(index) && index >= 0 && index < queue.entries.length) { closeModal(); void switchPage(index); } });
}
element('page-number').addEventListener('click', jumpDialog);
element('page-number').addEventListener('keydown', event => { if (event.key === 'Enter' || event.key === ' ') { event.preventDefault(); jumpDialog(); } });
element('copy').addEventListener('click', () => {
  const previous = queue.entries[queue.index - 1];
  if (current && previous && !working) {
    const edit = cloneEdit(current.record.edit), before = cropBounds(previous.record.edit), target = cropBounds(edit);
    edit.horizontal = previous.record.edit.horizontal.map(line => ({ id: uid(), position: target.top + (line.position - before.top) / (before.bottom - before.top) * (target.bottom - target.top) }));
    edit.vertical = previous.record.edit.vertical.map(line => ({ id: uid(), position: target.left + (line.position - before.left) / (before.right - before.left) * (target.right - target.left) }));
    edit.excluded = [];
    // Different original dimensions may require a wider minimum spacing.
    const h = current.record.height, w = current.record.width;
    if (!validCopied(edit, w, h)) { toast('上一张切线间距不适合当前图片，未复制', true); return; }
    commit(edit); toast('已复制上一张切线；保留本页裁边，所有区域恢复有效');
  }
});
function validCopied(edit: EditState, width: number, height: number): boolean {
  const bounds = cropBounds(edit);
  return validateLines(edit.horizontal, height) && validateLines(edit.vertical, width) && edit.horizontal.every(line => line.position - bounds.top >= minGap(height) && bounds.bottom - line.position >= minGap(height)) && edit.vertical.every(line => line.position - bounds.left >= minGap(width) && bounds.right - line.position >= minGap(width));
}
element('settings').addEventListener('click', showSettings);
element('export-all').addEventListener('click', () => { void batch(); });
element('results').addEventListener('click', showResults);
element('save-state').addEventListener('click', () => { void flush().catch(error => toast(`重试保存失败：${message(error)}`, true)); });
element('archive').addEventListener('click', () => { void archive(true); });
async function archive(allowSourcePrompt = false): Promise<void> {
  if (!current || working || !database) return;
  working = true; render(); busy('正在移入回收站…');
  try {
    await flush();
    const oldIndex = queue.index;
    let sourceMessage = '';
    if (isAndroid() && current.record.source) {
      const result = await trashSource(current.record.source, true, allowSourcePrompt);
      sourceMessage = result.changed ? '来源照片已移入系统回收站；' : `${result.reason}；`;
      changed(current.record); await flush();
    }
    await database.archive(current.record);
    queue.remove(current.record.id);
    current.preview.close(); current = undefined; editor.show(undefined);
    if (queue.entries.length) await switchPage(Math.min(oldIndex, queue.entries.length - 1), true);
    toast(`${sourceMessage}应用内原图和编辑状态已回收，可以恢复`);
  } catch (error) { toast(`移入回收站失败：${message(error)}`, true); }
  finally { working = false; busy(); render(); }
}
async function restored(records: TrashRecord[]): Promise<void> {
  if (!database) return;
  for (const item of records) if (!queue.entries.some(entry => entry.record.id === item.id)) queue.add(item.record, await database.thumbnail(item.id));
  const selectedId = current?.record.id;
  queue.entries.sort((a, b) => a.record.order - b.record.order || a.record.createdAt - b.record.createdAt);
  queue.index = selectedId ? queue.entries.findIndex(entry => entry.record.id === selectedId) : -1;
  if (!current && queue.entries.length) await switchPage(0);
  render();
}
element('trash').addEventListener('click', () => { if (!working && database) void showTrash(database, restored); });
for (const action of ['undo', 'redo'] as const) element(action).addEventListener('click', () => {
  if (working || !current) return;
  const edit = queue.current?.history[action]();
  if (edit) { current.record.edit = edit; current.record.revision++; editor.setEdit(edit); changed(current.record); render(); }
});
document.addEventListener('keydown', event => {
  if ((event.ctrlKey || event.metaKey) && event.key.toLowerCase() === 'z' && !(event.target instanceof HTMLInputElement) && !element('dialog-root').childElementCount) { event.preventDefault(); element(event.shiftKey ? 'redo' : 'undo').click(); }
});
document.addEventListener('dragover', event => event.preventDefault());
document.addEventListener('drop', event => { event.preventDefault(); void load(webImports([...(event.dataTransfer?.files ?? [])])); });
window.addEventListener('beforeunload', event => { if (dirty.size) { event.preventDefault(); event.returnValue = ''; } });
window.addEventListener('mathslice:database-upgrade', () => { working = true; render(); toast('数据库版本已更新，请重新打开此页面继续', true); });
async function start(): Promise<void> {
  busy('正在恢复本地图片…'); render();
  try {
    database = await Database.open();
    const pages = await database.pages();
    for (const record of pages) queue.add(record, await database.thumbnail(record.id));
    const last = await database.lastPage(), index = pages.findIndex(record => record.id === last);
    if (pages.length) await switchPage(index < 0 ? 0 : index, true);
    updateSaveState();
  } catch (error) { database = undefined; toast(`无法恢复本地数据，已有数据未删除：${message(error)}`, true); updateSaveState(); }
  finally { working = false; busy(); render(); showPermissionIntro(); }
}
void start();
