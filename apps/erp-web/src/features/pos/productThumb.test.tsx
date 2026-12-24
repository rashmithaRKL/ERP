import { renderToStaticMarkup } from 'react-dom/server';
import { describe, expect, it } from 'vitest';
import type { Row } from '../../lib/api';
import { ProductThumb, tilePhotos } from './ProductThumb';

describe('ProductThumb', () => {
  it('shows the initials when the product has no photo', () => {
    const html = renderToStaticMarkup(<ProductThumb name="Chocolate cake" src="" media={false} />);
    expect(html).toBe('<span class="pos-card-thumb" aria-hidden="true">CC</span>');
  });

  it('sizes the initials like a photo when other tiles have photos', () => {
    const html = renderToStaticMarkup(<ProductThumb name="Delivery charge" src="" media />);
    expect(html).toContain('class="pos-card-thumb pos-card-media"');
    expect(html).toContain('>DC<');
  });

  it('loads the photo lazily as a fixed square', () => {
    const html = renderToStaticMarkup(
      <ProductThumb name="Tea bun" src="/api/items/i/image?size=thumb&v=1" media />,
    );
    expect(html).toContain('class="pos-card-photo"');
    expect(html).toContain('loading="lazy"');
    expect(html).toContain('width="44"');
    expect(html).toContain('height="44"');
    expect(html).toContain('alt=""');
    expect(html).not.toContain('TB');
  });
});

describe('tilePhotos', () => {
  const catalog: Row[] = [
    { id: 'c1', item_id: 'cake', image_version: 2 },
    { id: 'c2', item_id: 'delivery', image_version: null },
  ];

  it('gives a catalogue tile its thumbnail and a photo-less one nothing', () => {
    const photoOf = tilePhotos(catalog);
    expect(photoOf([catalog[0]])).toBe('/api/items/cake/image?size=thumb&v=2');
    expect(photoOf([catalog[1]])).toBe('');
    expect(photoOf([{ id: 'k1', charge_code: 'DELIVERY' }])).toBe('');
  });

  it('lends a quick key or recent row the photo of the same catalogue item', () => {
    const photoOf = tilePhotos(catalog);
    expect(photoOf([{ id: 'k2', item_id: 'cake', label: 'Cake' }])).toBe(
      '/api/items/cake/image?size=thumb&v=2',
    );
    expect(photoOf([{ id: 'r1', item_id: 'cake', image_version: 5 }])).toBe(
      '/api/items/cake/image?size=thumb&v=5',
    );
  });
});
