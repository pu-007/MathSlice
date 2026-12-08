import { cloneEdit, uid } from '../model';
import type { Axis, Cell, CropBounds, EditState, PixelRect, SplitLine } from '../model';

export const MAX_LINES = 32;
export const emptyEdit = (): EditState => ({ horizontal: [], vertical: [], excluded: [] });
export const cropBounds = (edit: EditState): CropBounds => edit.crop ?? { left: 0, top: 0, right: 1, bottom: 1 };
export const minGap = (dimension: number): number => Math.max(8 / dimension, 0.004);

export function equalLines(count: number, dimension: number, prefix = 'line'): SplitLine[] {
  if (!Number.isInteger(count) || count < 0 || count > MAX_LINES || !Number.isFinite(dimension) || dimension < 1) {
    throw new Error('切线数量或图片尺寸不合法');
  }
  const actual = Math.min(count, Math.max(0, Math.floor(1 / minGap(dimension)) - 1));
  return Array.from({ length: actual }, (_, i) => ({ id: `${prefix}-${uid()}`, position: (i + 1) / (actual + 1) }));
}

export function validateLines(lines: SplitLine[], dimension: number): boolean {
  if (!Number.isFinite(dimension) || dimension < 1 || lines.length > MAX_LINES) return false;
  const ids = new Set<string>();
  let previous = 0;
  const gap = minGap(dimension);
  for (const line of lines) {
    if (!line || typeof line.id !== 'string' || !line.id || ids.has(line.id) || !Number.isFinite(line.position)) return false;
    if (line.position - previous < gap - 1e-9 || line.position >= 1) return false;
    ids.add(line.id);
    previous = line.position;
  }
  return !lines.length || 1 - previous >= gap - 1e-9;
}

export function cells(edit: EditState): Cell[] {
  const bounds = cropBounds(edit);
  const ys = [{ id: 'top', position: bounds.top }, ...edit.horizontal, { id: 'bottom', position: bounds.bottom }];
  const xs = [{ id: 'left', position: bounds.left }, ...edit.vertical, { id: 'right', position: bounds.right }];
  const excluded = new Set(edit.excluded);
  const result: Cell[] = [];
  for (let row = 0; row < ys.length - 1; row++) {
    for (let col = 0; col < xs.length - 1; col++) {
      const top = ys[row]!, bottom = ys[row + 1]!, left = xs[col]!, right = xs[col + 1]!;
      const key = [top.id, bottom.id, left.id, right.id].join('/');
      result.push({ key, row, col, top: top.position, bottom: bottom.position, left: left.position, right: right.position, excluded: excluded.has(key) });
    }
  }
  return result;
}

export function pixelRect(cell: Pick<Cell, 'left' | 'top' | 'right' | 'bottom'>, width: number, height: number): PixelRect | null {
  const values = [cell.left, cell.top, cell.right, cell.bottom, width, height];
  if (!values.every(Number.isFinite) || width < 1 || height < 1 || !Number.isInteger(width) || !Number.isInteger(height)) return null;
  if (cell.left < 0 || cell.top < 0 || cell.right > 1 || cell.bottom > 1 || cell.right <= cell.left || cell.bottom <= cell.top) return null;
  const x = Math.round(cell.left * width), y = Math.round(cell.top * height);
  const w = Math.round(cell.right * width) - x, h = Math.round(cell.bottom * height) - y;
  return w > 0 && h > 0 ? { x, y, width: w, height: h } : null;
}

export function cellAt(edit: EditState, x: number, y: number): Cell | undefined {
  if (x < 0 || x > 1 || y < 0 || y > 1) return undefined;
  const bounds = cropBounds(edit);
  return cells(edit).find(cell => x >= cell.left && (x < cell.right || (x === bounds.right && cell.right === bounds.right)) && y >= cell.top && (y < cell.bottom || (y === bounds.bottom && cell.bottom === bounds.bottom)));
}

export function toggleCell(edit: EditState, key: string): EditState {
  if (!cells(edit).some(cell => cell.key === key)) return edit;
  const excluded = new Set(edit.excluded);
  if (excluded.has(key)) excluded.delete(key); else excluded.add(key);
  return { ...edit, excluded: [...excluded] };
}

function remapExcluded(before: EditState, after: EditState): EditState {
  const old = cells(before);
  after.excluded = cells(after).filter(cell => {
    const sources = old.filter(source => Math.min(cell.right, source.right) - Math.max(cell.left, source.left) > 1e-9 && Math.min(cell.bottom, source.bottom) - Math.max(cell.top, source.top) > 1e-9);
    return sources.length > 0 && sources.every(source => source.excluded);
  }).map(cell => cell.key);
  return after;
}

export function addLine(edit: EditState, axis: Axis, dimension: number): EditState {
  const lines = edit[axis];
  if (lines.length >= MAX_LINES) throw new Error(`每个方向最多 ${MAX_LINES} 条切线`);
  const crop = cropBounds(edit);
  const boundaries = [axis === 'horizontal' ? crop.top : crop.left, ...lines.map(line => line.position), axis === 'horizontal' ? crop.bottom : crop.right];
  let best = -1, index = 0;
  for (let i = 0; i < boundaries.length - 1; i++) {
    const size = boundaries[i + 1]! - boundaries[i]!;
    if (size > best) { best = size; index = i; }
  }
  if (best < 2 * minGap(dimension) - 1e-9) throw new Error('切线已过于密集，无法继续添加');
  const next = cloneEdit(edit);
  next[axis].splice(index, 0, { id: uid(), position: (boundaries[index]! + boundaries[index + 1]!) / 2 });
  return remapExcluded(edit, next);
}

export function removeLine(edit: EditState, axis: Axis, id: string): EditState {
  if (!edit[axis].some(line => line.id === id)) return edit;
  const next = cloneEdit(edit);
  next[axis] = next[axis].filter(line => line.id !== id);
  return remapExcluded(edit, next);
}

export function moveLine(edit: EditState, axis: Axis, id: string, position: number, dimension: number): EditState {
  if (!Number.isFinite(position)) return edit;
  const lines = edit[axis], index = lines.findIndex(line => line.id === id);
  if (index < 0) return edit;
  const gap = minGap(dimension);
  const crop = cropBounds(edit);
  const low = (lines[index - 1]?.position ?? (axis === 'horizontal' ? crop.top : crop.left)) + gap;
  const high = (lines[index + 1]?.position ?? (axis === 'horizontal' ? crop.bottom : crop.right)) - gap;
  if (low > high) return edit;
  const next = cloneEdit(edit);
  next[axis][index]!.position = Math.max(low, Math.min(high, position));
  return next;
}

export function applyCrop(edit: EditState, crop: CropBounds, width: number, height: number): EditState {
  const rect = pixelRect(crop, width, height);
  if (!rect || rect.width < 16 || rect.height < 16) throw new Error('裁剪区域至少保留 16 × 16 个原图像素');
  const next = cloneEdit(edit);
  next.crop = { ...crop };
  next.horizontal = next.horizontal.filter(line => line.position - crop.top >= minGap(height) && crop.bottom - line.position >= minGap(height));
  next.vertical = next.vertical.filter(line => line.position - crop.left >= minGap(width) && crop.right - line.position >= minGap(width));
  return remapExcluded(edit, next);
}
