/**
 * MB-6g (V119) product photos: one JPEG, PNG or WebP of at most 300 KB per item, checked here before upload and again by
 * the API (by its first bytes). Reads name the photo's version, so a browser may cache each version for good.
 */
export const MAX_IMAGE_BYTES = 300 * 1024;
export const IMAGE_ACCEPT = 'image/jpeg,image/png,image/webp';

/** The photo (or its 256-pixel square thumbnail) of an item, or '' when it has none. */
export function itemImageUrl(itemId: unknown, version: unknown, size: 'full' | 'thumb' = 'full') {
  if (itemId == null || itemId === '' || version == null || version === '') return '';
  const v = encodeURIComponent(String(version));
  return `/api/items/${encodeURIComponent(String(itemId))}/image?size=${size}&v=${v}`;
}

/** The image type the first bytes name (JPEG, PNG or WebP), or null. */
export function sniffImage(bytes: Uint8Array): string | null {
  if (bytes.length >= 3 && bytes[0] === 0xff && bytes[1] === 0xd8 && bytes[2] === 0xff) return 'image/jpeg';
  const png = [0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a];
  if (bytes.length >= 8 && png.every((b, i) => bytes[i] === b)) return 'image/png';
  const ascii = (from: number, to: number) => String.fromCharCode(...bytes.slice(from, to));
  if (bytes.length >= 12 && ascii(0, 4) === 'RIFF' && ascii(8, 12) === 'WEBP') return 'image/webp';
  return null;
}

/** Why a chosen file cannot be a product photo (size first, then its bytes), or '' when it can. */
export async function imageFileProblem(file: File): Promise<string> {
  if (file.size === 0) return 'The file is empty.';
  if (file.size > MAX_IMAGE_BYTES)
    return `The photo is ${Math.ceil(file.size / 1024)} KB. Choose a JPEG, PNG or WebP photo of at most 300 KB.`;
  const head = new Uint8Array(await file.slice(0, 12).arrayBuffer());
  if (!sniffImage(head)) return 'Choose a JPEG, PNG or WebP photo.';
  return '';
}

/** The file as a `data:image/…;base64,` URL, typed by its bytes (the API refuses any other type). */
export async function imageDataUrl(file: File): Promise<string> {
  const bytes = new Uint8Array(await file.arrayBuffer());
  const type = sniffImage(bytes);
  if (!type) throw new Error('Choose a JPEG, PNG or WebP photo.');
  let binary = '';
  for (let i = 0; i < bytes.length; i += 0x8000)
    binary += String.fromCharCode(...bytes.subarray(i, i + 0x8000));
  return `data:${type};base64,${btoa(binary)}`;
}
