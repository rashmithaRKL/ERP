import { renderToStaticMarkup } from 'react-dom/server';
import { describe, expect, it } from 'vitest';
import { MAX_IMAGE_BYTES, imageDataUrl, imageFileProblem, itemImageUrl, sniffImage } from './itemImage';
import { ImagePicker } from './ItemImagePicker';

const JPEG = [0xff, 0xd8, 0xff, 0xe0, 0, 0x10, 0x4a, 0x46, 0x49, 0x46, 0, 1];
const PNG = [0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a, 0, 0, 0, 0x0d];
const WEBP = [...'RIFF']
  .map((c) => c.charCodeAt(0))
  .concat(
    [0, 0, 0, 0],
    [...'WEBP'].map((c) => c.charCodeAt(0)),
  );
const GIF = [...'GIF89a'].map((c) => c.charCodeAt(0)).concat([0, 0, 0, 0, 0, 0]);

const file = (bytes: number[], size = bytes.length, type = 'image/jpeg') => {
  const body = new Uint8Array(size);
  body.set(bytes.slice(0, size));
  return new File([body], 'photo', { type });
};

describe('product photo checks', () => {
  it('names a photo by item and version, and nothing without a version', () => {
    expect(itemImageUrl('item-1', 3)).toBe('/api/items/item-1/image?size=full&v=3');
    expect(itemImageUrl('a b', 1, 'thumb')).toBe('/api/items/a%20b/image?size=thumb&v=1');
    expect(itemImageUrl('item-1', null)).toBe('');
    expect(itemImageUrl('', 2)).toBe('');
  });

  it('tells JPEG, PNG and WebP apart by their first bytes', () => {
    expect(sniffImage(new Uint8Array(JPEG))).toBe('image/jpeg');
    expect(sniffImage(new Uint8Array(PNG))).toBe('image/png');
    expect(sniffImage(new Uint8Array(WEBP))).toBe('image/webp');
    expect(sniffImage(new Uint8Array(GIF))).toBeNull();
    expect(sniffImage(new Uint8Array([0xff, 0xd8]))).toBeNull();
  });

  it('refuses an empty, oversized or non-image file before upload', async () => {
    expect(await imageFileProblem(file([], 0))).toBe('The file is empty.');
    expect(await imageFileProblem(file(JPEG, MAX_IMAGE_BYTES + 1))).toBe(
      'The photo is 301 KB. Choose a JPEG, PNG or WebP photo of at most 300 KB.',
    );
    expect(await imageFileProblem(file(GIF, GIF.length, 'image/gif'))).toBe(
      'Choose a JPEG, PNG or WebP photo.',
    );
    expect(await imageFileProblem(file(JPEG, MAX_IMAGE_BYTES))).toBe('');
    expect(await imageFileProblem(file(WEBP))).toBe('');
  });

  it('types the data URL by the bytes, not the declared type', async () => {
    const url = await imageDataUrl(file(PNG, PNG.length, 'image/jpeg'));
    expect(url.startsWith('data:image/png;base64,')).toBe(true);
    expect(atob(url.slice('data:image/png;base64,'.length)).charCodeAt(1)).toBe(0x50);
    await expect(imageDataUrl(file(GIF))).rejects.toThrow('Choose a JPEG, PNG or WebP photo.');
  });
});

describe('ImagePicker', () => {
  const noop = () => undefined;

  it('offers to add a photo when there is none, with the fallback in the preview', () => {
    const html = renderToStaticMarkup(
      <ImagePicker src="" alt="Tea bun" onPick={noop} onRemove={noop} fallback={<b>TB</b>} />,
    );
    expect(html).toContain('<b>TB</b>');
    expect(html).toContain('Add photo');
    expect(html).not.toContain('Remove photo');
    expect(html).toContain('accept="image/jpeg,image/png,image/webp"');
    expect(html).toContain('JPEG, PNG or WebP, up to 300 KB.');
  });

  it('previews a photo and offers replace and remove', () => {
    const html = renderToStaticMarkup(
      <ImagePicker src="/api/items/i/image?size=full&v=2" alt="Tea bun" onPick={noop} onRemove={noop} />,
    );
    expect(html).toContain('src="/api/items/i/image?size=full&amp;v=2"');
    expect(html).toContain('alt="Tea bun"');
    expect(html).toContain('Replace photo');
    expect(html).toContain('Remove photo');
  });

  it('only shows the photo to someone who cannot edit the item', () => {
    const html = renderToStaticMarkup(
      <ImagePicker src="/x.jpg" alt="Tea bun" editable={false} onPick={noop} onRemove={noop} />,
    );
    expect(html).toContain('src="/x.jpg"');
    expect(html).not.toContain('<button');
    expect(html).not.toContain('type="file"');
  });
});
