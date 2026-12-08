import type { Axis, Cell, EditState, LoadedPage } from '../model';
import { cellAt, cells, cropBounds, moveLine } from './geometry';

export interface Selection { axis: Axis; id: string }
interface Gesture {
  pointer: number;
  startX: number;
  startY: number;
  original: EditState;
  line: Selection | undefined;
  moved: boolean;
  longPressed: boolean;
}
interface EditorEvents {
  edit: (edit: EditState) => void;
  cell: (cell: Cell) => void;
  export: (cell: Cell) => void;
  select: (selection: Selection | undefined) => void;
  remove: (selection: Selection) => void;
  swipe: (direction: number) => void;
}

export class CanvasEditor {
  private page: LoadedPage | undefined;
  private edit: EditState | undefined;
  private longPressTimer: number | undefined;
  private selection: Selection | undefined;
  private gesture: Gesture | undefined;
  private lastTap: { id: string; at: number } | undefined;
  private frame = 0;
  private rect = { x: 0, y: 0, width: 1, height: 1 };
  private pointers = new Set<number>();
  private ctx: CanvasRenderingContext2D;

  constructor(readonly canvas: HTMLCanvasElement, private events: EditorEvents) {
    const context = canvas.getContext('2d');
    if (!context) throw new Error('此设备不支持 Canvas 2D');
    this.ctx = context;
    new ResizeObserver(() => this.requestDraw()).observe(canvas.parentElement!);
    canvas.addEventListener('pointerdown', event => this.down(event));
    canvas.addEventListener('pointermove', event => this.move(event));
    canvas.addEventListener('pointerup', event => this.up(event));
    canvas.addEventListener('pointercancel', event => this.cancel(event.pointerId));
    canvas.addEventListener('lostpointercapture', event => { if (this.gesture?.pointer === event.pointerId) this.cancel(event.pointerId); });
    canvas.addEventListener('keydown', event => this.key(event));
    canvas.addEventListener('contextmenu', event => event.preventDefault());
  }

  show(page: LoadedPage | undefined): void {
    this.cancel();
    this.page = page;
    this.edit = page?.record.edit;
    this.selection = undefined;
    this.lastTap = undefined;
    this.events.select(undefined);
    this.requestDraw();
  }
  setEdit(edit: EditState): void {
    this.edit = edit;
    if (this.selection && !edit[this.selection.axis].some(line => line.id === this.selection!.id)) this.select(undefined);
    this.requestDraw();
  }
  get selected(): Selection | undefined { return this.selection; }
  private select(selection: Selection | undefined): void { this.selection = selection; this.events.select(selection); this.requestDraw(); }
  private position(event: PointerEvent): { x: number; y: number; localX: number; localY: number } {
    const bounds = this.canvas.getBoundingClientRect();
    const localX = event.clientX - bounds.left, localY = event.clientY - bounds.top;
    const crop = this.edit ? cropBounds(this.edit) : { left: 0, top: 0, right: 1, bottom: 1 };
    return { x: crop.left + (localX - this.rect.x) / this.rect.width * (crop.right - crop.left), y: crop.top + (localY - this.rect.y) / this.rect.height * (crop.bottom - crop.top), localX, localY };
  }
  private hit(localX: number, localY: number, touch: boolean): Selection | undefined {
    if (!this.edit || localX < this.rect.x - 24 || localX > this.rect.x + this.rect.width + 24 || localY < this.rect.y - 24 || localY > this.rect.y + this.rect.height + 24) return undefined;
    const crop = cropBounds(this.edit);
    const radius = touch ? 22 : 12;
    const hits: { axis: Axis; id: string; distance: number; handle: boolean }[] = [];
    for (const line of this.edit.horizontal) {
      const distance = Math.abs(localY - (this.rect.y + (line.position - crop.top) / (crop.bottom - crop.top) * this.rect.height));
      if (distance <= radius) hits.push({ axis: 'horizontal', id: line.id, distance, handle: Math.abs(localX - this.rect.x) < 24 });
    }
    for (const line of this.edit.vertical) {
      const distance = Math.abs(localX - (this.rect.x + (line.position - crop.left) / (crop.right - crop.left) * this.rect.width));
      if (distance <= radius) hits.push({ axis: 'vertical', id: line.id, distance, handle: Math.abs(localY - (this.rect.y + this.rect.height)) < 24 });
    }
    hits.sort((a, b) => Number(b.handle) - Number(a.handle) || a.distance - b.distance || Number(b.id === this.selection?.id) - Number(a.id === this.selection?.id));
    const best = hits[0];
    return best ? { axis: best.axis, id: best.id } : undefined;
  }
  private down(event: PointerEvent): void {
    if (!this.page || !this.edit || (event.pointerType === 'mouse' && event.button !== 0)) return;
    this.pointers.add(event.pointerId);
    if (this.pointers.size > 1) { this.cancel(); return; }
    const p = this.position(event);
    const crop = cropBounds(this.edit);
    const line = this.hit(p.localX, p.localY, event.pointerType !== 'mouse');
    if (!line && (p.x < crop.left || p.y < crop.top || p.x > crop.right || p.y > crop.bottom)) { this.pointers.delete(event.pointerId); return; }
    this.gesture = { pointer: event.pointerId, startX: event.clientX, startY: event.clientY, original: this.edit, line, moved: false, longPressed: false };
    if (!line) this.longPressTimer = window.setTimeout(() => {
      const gesture = this.gesture;
      if (!gesture || gesture.moved || gesture.pointer !== event.pointerId || !this.edit) return;
      const cell = cellAt(this.edit, p.x, p.y);
      gesture.longPressed = true;
      if (cell) this.events.export(cell);
    }, 550);
    this.select(line);
    this.canvas.setPointerCapture(event.pointerId);
    this.canvas.focus({ preventScroll: true });
    event.preventDefault();
  }
  private move(event: PointerEvent): void {
    const gesture = this.gesture;
    if (!gesture || gesture.pointer !== event.pointerId || !this.page) return;
    if (Math.hypot(event.clientX - gesture.startX, event.clientY - gesture.startY) > 6) {
      gesture.moved = true;
      this.lastTap = undefined;
      this.clearLongPress();
    }
    if (gesture.line && gesture.moved) {
      const p = this.position(event);
      const { axis, id } = gesture.line;
      this.edit = moveLine(gesture.original, axis, id, axis === 'horizontal' ? p.y : p.x, axis === 'horizontal' ? this.page.record.height : this.page.record.width);
      this.requestDraw();
    }
  }
  private up(event: PointerEvent): void {
    this.pointers.delete(event.pointerId);
    const gesture = this.gesture;
    this.clearLongPress();
    if (!gesture || gesture.pointer !== event.pointerId || !this.edit) return;
    this.gesture = undefined;
    if (this.canvas.hasPointerCapture(event.pointerId)) this.canvas.releasePointerCapture(event.pointerId);
    if (gesture.longPressed) return;
    if (gesture.line) {
      if (gesture.moved) { this.events.edit(this.edit); return; }
      const now = performance.now();
      if (this.lastTap?.id === gesture.line.id && now - this.lastTap.at < 350) {
        this.lastTap = undefined;
        this.events.remove(gesture.line);
      } else this.lastTap = { id: gesture.line.id, at: now };
      return;
    }
    const dx = event.clientX - gesture.startX, dy = event.clientY - gesture.startY;
    if (Math.abs(dx) > 65 && Math.abs(dx) > Math.abs(dy) * 1.5) { this.events.swipe(dx < 0 ? 1 : -1); return; }
    if (!gesture.moved) {
      const p = this.position(event), cell = cellAt(this.edit, p.x, p.y);
      if (cell) this.events.cell(cell);
    }
  }
  cancel(pointer?: number): void {
    this.clearLongPress();
    if (pointer !== undefined) this.pointers.delete(pointer);
    const gesture = this.gesture;
    if (gesture) {
      this.edit = gesture.original;
      this.gesture = undefined;
      if (this.canvas.hasPointerCapture(gesture.pointer)) this.canvas.releasePointerCapture(gesture.pointer);
      this.requestDraw();
    }
    this.lastTap = undefined;
  }
  private clearLongPress(): void { if (this.longPressTimer !== undefined) { clearTimeout(this.longPressTimer); this.longPressTimer = undefined; } }
  private key(event: KeyboardEvent): void {
    if (!this.selection || !this.edit || !this.page) return;
    const { axis, id } = this.selection;
    if (event.key === 'Delete' || event.key === 'Backspace') { event.preventDefault(); this.events.remove(this.selection); return; }
    const direction = axis === 'horizontal' ? ({ ArrowUp: -1, ArrowDown: 1 } as Record<string, number>)[event.key] : ({ ArrowLeft: -1, ArrowRight: 1 } as Record<string, number>)[event.key];
    if (!direction) return;
    event.preventDefault();
    const dimension = axis === 'horizontal' ? this.page.record.height : this.page.record.width;
    const line = this.edit[axis].find(value => value.id === id);
    if (line) this.events.edit(moveLine(this.edit, axis, id, line.position + direction * (event.shiftKey ? 10 : 1) / dimension, dimension));
  }
  requestDraw(): void {
    if (!this.frame) this.frame = requestAnimationFrame(() => { this.frame = 0; this.draw(); });
  }
  private draw(): void {
    const host = this.canvas.parentElement!;
    const width = Math.max(1, host.clientWidth), height = Math.max(1, host.clientHeight);
    const dpr = Math.min(window.devicePixelRatio || 1, 2);
    if (this.canvas.width !== Math.round(width * dpr) || this.canvas.height !== Math.round(height * dpr)) {
      this.canvas.width = Math.round(width * dpr);
      this.canvas.height = Math.round(height * dpr);
    }
    this.canvas.style.width = `${width}px`;
    this.canvas.style.height = `${height}px`;
    const ctx = this.ctx;
    ctx.setTransform(dpr, 0, 0, dpr, 0, 0);
    ctx.clearRect(0, 0, width, height);
    if (!this.page || !this.edit) return;
    const { record, preview } = this.page;
    const crop = cropBounds(this.edit), rangeX = crop.right - crop.left, rangeY = crop.bottom - crop.top;
    const croppedWidth = record.width * rangeX, croppedHeight = record.height * rangeY;
    const scale = Math.min(Math.max(1, width - 40) / croppedWidth, Math.max(1, height - 30) / croppedHeight);
    this.rect = { x: (width - croppedWidth * scale) / 2, y: (height - croppedHeight * scale) / 2, width: croppedWidth * scale, height: croppedHeight * scale };
    const rect = this.rect;
    ctx.save();
    ctx.shadowColor = '#132c2118'; ctx.shadowBlur = 16; ctx.shadowOffsetY = 4;
    ctx.fillStyle = '#fff'; ctx.fillRect(rect.x, rect.y, rect.width, rect.height);
    ctx.restore();
    ctx.drawImage(preview, crop.left * preview.width, crop.top * preview.height, rangeX * preview.width, rangeY * preview.height, rect.x, rect.y, rect.width, rect.height);
    for (const cell of cells(this.edit)) {
      const x = rect.x + (cell.left - crop.left) / rangeX * rect.width, y = rect.y + (cell.top - crop.top) / rangeY * rect.height;
      const w = (cell.right - cell.left) / rangeX * rect.width, h = (cell.bottom - cell.top) / rangeY * rect.height;
      if (cell.excluded) {
        // Lighten the source, then add a neutral gray veil so ignored content remains readable.
        ctx.fillStyle = '#ffffff80'; ctx.fillRect(x, y, w, h);
        ctx.fillStyle = '#83888338'; ctx.fillRect(x, y, w, h);
      }
      if (w > 36 && h > 26) {
        const text = cell.excluded ? '已忽略' : `${cell.row + 1}·${cell.col + 1}`;
        ctx.font = '11px system-ui';
        ctx.fillStyle = cell.excluded ? '#525e55e6' : '#ffffffdb';
        const textWidth = ctx.measureText(text).width;
        ctx.fillRect(x + 5, y + 5, textWidth + 10, 19);
        ctx.fillStyle = cell.excluded ? '#fff' : '#40604c';
        ctx.fillText(text, x + 10, y + 18);
      }
    }
    for (const axis of ['horizontal', 'vertical'] as const) {
      for (const line of this.edit[axis]) {
        const selected = this.selection?.id === line.id;
        const x = axis === 'vertical' ? rect.x + (line.position - crop.left) / rangeX * rect.width : rect.x;
        const y = axis === 'horizontal' ? rect.y + (line.position - crop.top) / rangeY * rect.height : rect.y;
        ctx.beginPath(); ctx.moveTo(x, y);
        ctx.lineTo(axis === 'horizontal' ? rect.x + rect.width : x, axis === 'vertical' ? rect.y + rect.height : y);
        ctx.strokeStyle = '#ffffffdd'; ctx.lineWidth = selected ? 4 : 3; ctx.stroke();
        ctx.strokeStyle = selected ? '#df751b' : '#23805a'; ctx.lineWidth = selected ? 2 : 1.4; ctx.stroke();
        const hx = axis === 'horizontal' ? rect.x : x, hy = axis === 'vertical' ? rect.y + rect.height : y;
        ctx.beginPath(); ctx.arc(hx, hy, selected ? 6 : 4.5, 0, Math.PI * 2);
        ctx.fillStyle = selected ? '#df751b' : '#23805a'; ctx.fill(); ctx.strokeStyle = '#fff'; ctx.lineWidth = 1.5; ctx.stroke();
      }
    }
  }
}
