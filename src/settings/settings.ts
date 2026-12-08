export interface Settings { defaultRows: number; defaultCols: number; autoTrash: boolean }
export const defaults: Settings = { defaultRows: 2, defaultCols: 0, autoTrash: false };
const key = 'mathslice:settings:v1';
export function readSettings(): Settings {
  const raw: unknown = JSON.parse(localStorage.getItem(key) ?? '{}');
  if (typeof raw !== 'object' || raw === null) return { ...defaults };
  const value = raw as Record<string, unknown>;
  const valid = (input: unknown): input is number => typeof input === 'number' && Number.isInteger(input) && input >= 0 && input <= 32;
  return { defaultRows: valid(value.defaultRows) ? value.defaultRows : defaults.defaultRows, defaultCols: valid(value.defaultCols) ? value.defaultCols : defaults.defaultCols, autoTrash: value.autoTrash === true };
}
export function writeSettings(settings: Settings): void { localStorage.setItem(key, JSON.stringify(settings)); }
