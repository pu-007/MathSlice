import type { Cell, ImageAsset } from '../model';
import { pixelRect } from '../editor/geometry';

export const PREVIEW_EDGE = 2048;
export const MAX_PIXELS = 48_000_000;
const MAX_BYTES = 80 * 1024 * 1024;

export function canvasBlob(canvas: HTMLCanvasElement, type = 'image/png', quality?: number): Promise<Blob> {
  return new Promise((resolve, reject) => canvas.toBlob(blob => blob ? resolve(blob) : reject(new Error('图片编码失败，可能超出设备画布限制')), type, quality));
}

// A bounded header read prevents known decompression bombs before full decoding.
export async function headerSize(blob: Blob): Promise<{ width: number; height: number } | undefined> {
  const data = new DataView(await blob.slice(0, 256 * 1024).arrayBuffer());
  if (data.byteLength >= 24 && data.getUint32(0) === 0x89504e47 && data.getUint32(4) === 0x0d0a1a0a) {
    return { width: data.getUint32(16), height: data.getUint32(20) };
  }
  if (data.byteLength > 4 && data.getUint16(0) === 0xffd8) {
    let offset = 2;
    while (offset + 4 < data.byteLength) {
      if (data.getUint8(offset) !== 0xff) break;
      const marker = data.getUint8(offset + 1);
      if (marker === 0xda || marker === 0xd9) break;
      const length = data.getUint16(offset + 2);
      if (length < 2) break;
      if ([0xc0, 0xc1, 0xc2, 0xc3, 0xc5, 0xc6, 0xc7, 0xc9, 0xca, 0xcb, 0xcd, 0xce, 0xcf].includes(marker) && offset + 9 <= data.byteLength) {
        return { width: data.getUint16(offset + 7), height: data.getUint16(offset + 5) };
      }
      offset += length + 2;
    }
  }
  if (data.byteLength >= 30 && data.getUint32(0) === 0x52494646 && data.getUint32(8) === 0x57454250) {
    const type = data.getUint32(12);
    if (type === 0x56503858) {
      const u24 = (offset: number): number => data.getUint8(offset) + (data.getUint8(offset + 1) << 8) + (data.getUint8(offset + 2) << 16);
      if ((data.getUint8(20) & 2) !== 0) throw new Error('暂不支持动画 WebP，请转换为静态图片');
      return { width: 1 + u24(24), height: 1 + u24(27) };
    }
    if (type === 0x5650384c && data.getUint8(20) === 0x2f) {
      const bits = data.getUint32(21, true);
      return { width: (bits & 0x3fff) + 1, height: ((bits >>> 14) & 0x3fff) + 1 };
    }
    if (type === 0x56503820 && data.getUint8(23) === 0x9d && data.getUint8(24) === 0x01 && data.getUint8(25) === 0x2a) {
      return { width: data.getUint16(26, true) & 0x3fff, height: data.getUint16(28, true) & 0x3fff };
    }
  }
  return undefined;
}

export async function decode(blob: Blob, maxEdge?: number): Promise<ImageBitmap> {
  const options: ImageBitmapOptions = { imageOrientation: 'from-image' };
  if (maxEdge) {
    // Resize requires oriented dimensions; callers pass an already bounded preview Blob on restoration.
    const original = await createImageBitmap(blob, options);
    if (Math.max(original.width, original.height) <= maxEdge) return original;
    const scale = maxEdge / Math.max(original.width, original.height);
    try {
      return await createImageBitmap(original, { resizeWidth: Math.max(1, Math.round(original.width * scale)), resizeHeight: Math.max(1, Math.round(original.height * scale)), resizeQuality: 'high' });
    } finally { original.close(); }
  }
  return createImageBitmap(blob, options);
}

export async function importImage(file: File): Promise<{ width: number; height: number; preview: ImageBitmap; asset: ImageAsset }> {
  if (/\.(heic|heif)$/i.test(file.name) || /hei[cf]/i.test(file.type)) throw new Error('暂不支持 HEIC/HEIF，请先转换为 JPEG、PNG 或 WebP');
  if (file.size > MAX_BYTES) throw new Error('文件超过 80 MiB，请先在扫描软件中分为较小的页面');
  if (!file.size) throw new Error('图片文件为空');
  const bytes = new Uint8Array(await file.slice(0, 12).arrayBuffer());
  const recognized = (bytes[0] === 0xff && bytes[1] === 0xd8) || (bytes[0] === 0x89 && bytes[1] === 0x50) || (bytes[0] === 0x52 && bytes[1] === 0x49);
  if (!recognized) throw new Error('请选择 JPEG、PNG 或静态 WebP 图片');
  const size = await headerSize(file);
  if (size && (size.width * size.height > MAX_PIXELS || size.width < 1 || size.height < 1 || Math.max(size.width, size.height) > 32767)) {
    throw new Error('图片超过 4800 万像素或边长限制，请先减小页面尺寸');
  }
  let full: ImageBitmap;
  try { full = await decode(file); } catch { throw new Error('无法解码图片，文件可能已损坏或设备内存不足'); }
  try {
    const { width, height } = full;
    if (width * height > MAX_PIXELS || Math.max(width, height) > 32767) throw new Error('图片超过设备处理上限，请先减小页面尺寸');
    const scale = Math.min(1, PREVIEW_EDGE / Math.max(width, height));
    const preview = await createImageBitmap(full, { resizeWidth: Math.max(1, Math.round(width * scale)), resizeHeight: Math.max(1, Math.round(height * scale)), resizeQuality: 'high' });
    try {
      const thumb = document.createElement('canvas');
      const thumbScale = Math.min(1, 160 / Math.max(width, height));
      thumb.width = Math.max(1, Math.round(width * thumbScale));
      thumb.height = Math.max(1, Math.round(height * thumbScale));
      const ctx = thumb.getContext('2d');
      if (!ctx) throw new Error('设备不支持 Canvas 2D');
      ctx.drawImage(preview, 0, 0, thumb.width, thumb.height);
      const thumbnail = await canvasBlob(thumb, 'image/webp', 0.75);
      thumb.width = thumb.height = 0;
      const previewCanvas = document.createElement('canvas');
      previewCanvas.width = preview.width; previewCanvas.height = preview.height;
      try {
        const previewContext = previewCanvas.getContext('2d');
        if (!previewContext) throw new Error('无法生成预览图片');
        previewContext.drawImage(preview, 0, 0);
        const previewBlob = await canvasBlob(previewCanvas, 'image/webp', 0.92);
        return { width, height, preview, asset: { original: file, thumbnail, preview: previewBlob } };
      } finally { previewCanvas.width = previewCanvas.height = 0; }
    } catch (error) { preview.close(); throw error; }
  } finally { full.close(); }
}

export async function crop(source: ImageBitmap, cell: Cell): Promise<Blob> {
  const rect = pixelRect(cell, source.width, source.height);
  if (!rect) throw new Error('裁切区域没有有效面积');
  const canvas = document.createElement('canvas');
  canvas.width = rect.width;
  canvas.height = rect.height;
  try {
    const ctx = canvas.getContext('2d');
    if (!ctx) throw new Error('无法创建裁切画布，设备内存可能不足');
    ctx.drawImage(source, rect.x, rect.y, rect.width, rect.height, 0, 0, rect.width, rect.height);
    return await canvasBlob(canvas);
  } finally { canvas.width = canvas.height = 0; }
}
