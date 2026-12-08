export type Axis = 'horizontal' | 'vertical';
export interface SplitLine { id: string; position: number }
export interface EditState {
  horizontal: SplitLine[];
  vertical: SplitLine[];
  excluded: string[];
  crop?: CropBounds;
}
export interface CropBounds { left: number; top: number; right: number; bottom: number }
export interface PageRecord {
  id: string;
  name: string;
  width: number;
  height: number;
  createdAt: number;
  order: number;
  revision: number;
  edit: EditState;
  fingerprint?: string;
  lastExport?: ExportSummary;
  source?: SourceImage;
}
export interface SourceImage { uri: string; mediaUri: string | null; trashed: boolean }
export interface ExportItem { key: string; name: string; status: 'saved' | 'download-requested' | 'failed'; error?: string }
export interface ExportSummary { at: number; revision: number; items: ExportItem[] }
export interface ImageAsset { original: Blob; thumbnail: Blob; preview: Blob }
export interface LoadedPage { record: PageRecord; asset: ImageAsset; preview: ImageBitmap }
export interface Cell {
  key: string;
  row: number;
  col: number;
  left: number;
  top: number;
  right: number;
  bottom: number;
  excluded: boolean;
}
export interface PixelRect { x: number; y: number; width: number; height: number }

export function uid(): string {
  return Array.from(crypto.getRandomValues(new Uint8Array(16)), value => value.toString(16).padStart(2, '0')).join('');
}
export function message(error: unknown): string {
  if (error instanceof Error) return error.message;
  return String(error);
}
export function cloneEdit(edit: EditState): EditState {
  const result: EditState = { horizontal: edit.horizontal.map(line => ({ ...line })), vertical: edit.vertical.map(line => ({ ...line })), excluded: [...edit.excluded] };
  if (edit.crop) result.crop = { ...edit.crop };
  return result;
}
