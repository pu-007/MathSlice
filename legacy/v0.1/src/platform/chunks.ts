export const CHUNK_BYTES = 192 * 1024;

// FileReader does the conversion without a JavaScript loop over every byte.
export function base64Chunk(blob: Blob): Promise<string> {
  return new Promise((resolve, reject) => {
    const reader = new FileReader();
    reader.onload = () => resolve((reader.result as string).split(',')[1]!);
    reader.onerror = () => reject(reader.error ?? new Error('无法读取图片分块'));
    reader.readAsDataURL(blob);
  });
}
