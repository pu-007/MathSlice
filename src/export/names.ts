import { uid } from '../model';

export function outputName(source: string, page: number, row: number, col: number, now = Date.now(), unique = uid()): string {
  const stem = source.replace(/\.[^.]+$/, '').replace(/[<>:"/\\|?*\u0000-\u001f\u007f]/g, '_').replace(/[.\s]+$/, '').slice(0, 70) || 'MathSlice';
  const time = new Date(now).toISOString().replace(/[-:.]/g, '');
  return `${stem}_p${page}_r${row + 1}c${col + 1}_${time}_${unique.slice(0, 12)}.png`;
}
