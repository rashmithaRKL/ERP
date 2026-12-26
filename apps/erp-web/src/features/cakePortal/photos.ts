/** V131 reference photos: the server takes a JPEG, PNG or WebP of at most 300 KB each, three at most. */
export const MAX_PHOTOS = 3;
export const MAX_PHOTO_BYTES = 300 * 1024;

/** The decoded size of a base64 data URL. */
export function dataUrlBytes(dataUrl: string) {
  const comma = dataUrl.indexOf(',');
  const body = comma < 0 ? '' : dataUrl.slice(comma + 1);
  const padding = body.endsWith('==') ? 2 : body.endsWith('=') ? 1 : 0;
  return Math.floor((body.length * 3) / 4) - padding;
}

/** Width and height that fit `max` on the longer side, keeping the proportions. */
export function fitWithin(width: number, height: number, max: number) {
  const scale = Math.min(1, max / Math.max(width, height));
  return { width: Math.max(1, Math.round(width * scale)), height: Math.max(1, Math.round(height * scale)) };
}

/**
 * A phone photo made small enough to send: drawn on a canvas at most 1600 px on its longer side and saved as JPEG,
 * smaller and at a lower quality until it is at most 300 KB. Runs in the browser only.
 */
export async function shrinkPhoto(file: Blob): Promise<string> {
  if (!/^image\/(jpeg|png|webp|heic|heif)$/.test(file.type) && file.type !== '')
    throw new Error('Not a picture');
  const bitmap = await createImageBitmap(file);
  try {
    for (const [side, quality] of [
      [1600, 0.85],
      [1280, 0.8],
      [1024, 0.75],
      [800, 0.7],
      [640, 0.65],
      [480, 0.6],
    ] as const) {
      const size = fitWithin(bitmap.width, bitmap.height, side);
      const canvas = document.createElement('canvas');
      canvas.width = size.width;
      canvas.height = size.height;
      const context = canvas.getContext('2d');
      if (!context) throw new Error('No canvas');
      context.fillStyle = '#fff';
      context.fillRect(0, 0, size.width, size.height);
      context.drawImage(bitmap, 0, 0, size.width, size.height);
      const dataUrl = canvas.toDataURL('image/jpeg', quality);
      if (dataUrl.startsWith('data:image/jpeg') && dataUrlBytes(dataUrl) <= MAX_PHOTO_BYTES) return dataUrl;
    }
    throw new Error('Too large');
  } finally {
    bitmap.close();
  }
}
