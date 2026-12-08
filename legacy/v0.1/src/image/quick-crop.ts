import type { CropBounds, LoadedPage } from '../model';
import { cropBounds, pixelRect } from '../editor/geometry';
import { closeModal, dialog } from '../ui/dialog';
import { element } from '../ui/shell';

type Edge = 'left' | 'right' | 'top' | 'bottom';
export function quickCrop(page: LoadedPage, apply: (bounds: CropBounds) => void): void {
  const content = dialog('快速裁边', '<p>拖动四角或边缘去掉多余边框；拖动框内可移动选区。原图保留，应用后可撤销。</p><div class="crop-stage"><canvas id="crop-canvas" aria-label="拖动裁剪框的角点和边缘调整保留区域"></canvas></div><p id="crop-size"></p><div class="crop-actions"><button id="crop-reset" class="button secondary">恢复完整图片</button><button id="crop-apply" class="button primary">应用裁边</button></div>');
  content.closest('.dialog')!.classList.add('crop-dialog');
  const canvas = element<HTMLCanvasElement>('crop-canvas');
  const root = element('dialog-root');
  const ctx = canvas.getContext('2d');
  if (!ctx) throw new Error('无法创建裁边画布');
  let draft = { ...cropBounds(page.record.edit) };
  let rect = { x: 0, y: 0, width: 1, height: 1 };
  let drag: { pointer: number; startX: number; startY: number; before: CropBounds; edges: Edge[] } | undefined;
  let drawFrame = 0;
  const { width, height } = page.record;
  function draw(): void {
    const w = Math.max(1, canvas.parentElement!.clientWidth), h = Math.max(1, canvas.parentElement!.clientHeight), dpr = Math.min(devicePixelRatio || 1, 2);
    const pixelWidth = Math.round(w * dpr), pixelHeight = Math.round(h * dpr);
    if (canvas.width !== pixelWidth) canvas.width = pixelWidth;
    if (canvas.height !== pixelHeight) canvas.height = pixelHeight;
    if (canvas.style.width !== `${w}px`) canvas.style.width = `${w}px`;
    if (canvas.style.height !== `${h}px`) canvas.style.height = `${h}px`;
    ctx!.setTransform(dpr, 0, 0, dpr, 0, 0); ctx!.clearRect(0, 0, w, h);
    const scale = Math.min((w - 36) / width, (h - 36) / height);
    rect = { x: (w - width * scale) / 2, y: (h - height * scale) / 2, width: width * scale, height: height * scale };
    ctx!.drawImage(page.preview, rect.x, rect.y, rect.width, rect.height);
    const left = rect.x + draft.left * rect.width, top = rect.y + draft.top * rect.height;
    const right = rect.x + draft.right * rect.width, bottom = rect.y + draft.bottom * rect.height;
    ctx!.fillStyle = '#21372ca0';
    ctx!.fillRect(rect.x, rect.y, rect.width, top - rect.y);
    ctx!.fillRect(rect.x, bottom, rect.width, rect.y + rect.height - bottom);
    ctx!.fillRect(rect.x, top, left - rect.x, bottom - top);
    ctx!.fillRect(right, top, rect.x + rect.width - right, bottom - top);
    ctx!.strokeStyle = '#fff'; ctx!.lineWidth = 2; ctx!.strokeRect(left, top, right - left, bottom - top);
    for (const [x, y] of [[left, top], [right, top], [left, bottom], [right, bottom], [(left + right) / 2, top], [(left + right) / 2, bottom], [left, (top + bottom) / 2], [right, (top + bottom) / 2]]) {
      ctx!.fillStyle = '#fff'; ctx!.fillRect(x! - 5, y! - 5, 10, 10);
      ctx!.strokeStyle = '#226347'; ctx!.lineWidth = 1.5; ctx!.strokeRect(x! - 5, y! - 5, 10, 10);
    }
    const pixels = pixelRect(draft, width, height);
    element('crop-size').textContent = pixels ? `保留 ${pixels.width} × ${pixels.height} 原图像素` : '请调整有效裁边区域';
  }
  const scheduleDraw = (): void => {
    if (drawFrame) return;
    drawFrame = requestAnimationFrame(() => { drawFrame = 0; if (root.contains(canvas)) draw(); });
  };
  const cancelDrag = (): void => {
    if (!drag) return;
    draft = drag.before;
    drag = undefined;
    scheduleDraw();
  };
  const observer = new ResizeObserver(scheduleDraw); observer.observe(canvas.parentElement!);
  const cleanup = new MutationObserver(() => { if (!root.contains(canvas)) { observer.disconnect(); cleanup.disconnect(); if (drawFrame) cancelAnimationFrame(drawFrame); drawFrame = 0; } });
  cleanup.observe(root, { childList: true });
  const position = (event: PointerEvent): { x: number; y: number } => {
    const box = canvas.getBoundingClientRect();
    return { x: (event.clientX - box.left - rect.x) / rect.width, y: (event.clientY - box.top - rect.y) / rect.height };
  };
  canvas.addEventListener('pointerdown', event => {
    if (drag) { cancelDrag(); return; }
    if (event.pointerType === 'mouse' && event.button !== 0) return;
    const p = position(event), thresholdX = 24 / rect.width, thresholdY = 24 / rect.height;
    const edges: Edge[] = [];
    if (Math.abs(p.x - draft.left) <= thresholdX) edges.push('left'); else if (Math.abs(p.x - draft.right) <= thresholdX) edges.push('right');
    if (Math.abs(p.y - draft.top) <= thresholdY) edges.push('top'); else if (Math.abs(p.y - draft.bottom) <= thresholdY) edges.push('bottom');
    if (!edges.length && (p.x < draft.left || p.x > draft.right || p.y < draft.top || p.y > draft.bottom)) return;
    drag = { pointer: event.pointerId, startX: p.x, startY: p.y, before: { ...draft }, edges };
    canvas.setPointerCapture(event.pointerId); event.preventDefault();
  });
  canvas.addEventListener('pointermove', event => {
    if (!drag || drag.pointer !== event.pointerId) return;
    const p = position(event), before = drag.before, dx = p.x - drag.startX, dy = p.y - drag.startY;
    const minX = Math.max(16 / width, 0.02), minY = Math.max(16 / height, 0.02);
    const clamp = (value: number, low: number, high: number): number => Math.max(low, Math.min(high, value));
    draft = { ...before };
    if (drag.edges.includes('left')) draft.left = clamp(before.left + dx, 0, before.right - minX);
    if (drag.edges.includes('right')) draft.right = clamp(before.right + dx, before.left + minX, 1);
    if (drag.edges.includes('top')) draft.top = clamp(before.top + dy, 0, before.bottom - minY);
    if (drag.edges.includes('bottom')) draft.bottom = clamp(before.bottom + dy, before.top + minY, 1);
    if (!drag.edges.length) {
      const shiftX = clamp(dx, -before.left, 1 - before.right), shiftY = clamp(dy, -before.top, 1 - before.bottom);
      draft = { left: before.left + shiftX, right: before.right + shiftX, top: before.top + shiftY, bottom: before.bottom + shiftY };
    }
    scheduleDraw();
  });
  canvas.addEventListener('pointerup', event => { if (drag?.pointer === event.pointerId) { drag = undefined; if (canvas.hasPointerCapture(event.pointerId)) canvas.releasePointerCapture(event.pointerId); } });
  canvas.addEventListener('pointercancel', cancelDrag);
  canvas.addEventListener('lostpointercapture', cancelDrag);
  element('crop-reset').addEventListener('click', () => { draft = { left: 0, top: 0, right: 1, bottom: 1 }; scheduleDraw(); });
  element('crop-apply').addEventListener('click', () => { apply(draft); closeModal(); });
  draw();
}
