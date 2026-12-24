import { useState } from 'react';
import type { Row } from '../../lib/api';
import { text } from '../../lib/format';
import { itemImageUrl } from '../products/itemImage';
import { initials } from './sale';
import './pos-card-photo.css';

/**
 * MB-6g: a till tile's thumbnail: the product photo (lazy, square), or the initials badge when the product has none or
 * its photo fails to load. `media` sizes the initials like a photo, so a grid with any photo keeps one tile height.
 */
export function ProductThumb({ name, src, media }: { name: string; src: string; media: boolean }) {
  const [failed, setFailed] = useState('');
  if (src && failed !== src)
    return (
      <img
        className="pos-card-photo"
        src={src}
        alt=""
        width={44}
        height={44}
        loading="lazy"
        decoding="async"
        onError={() => setFailed(src)}
      />
    );
  return (
    <span className={media ? 'pos-card-thumb pos-card-media' : 'pos-card-thumb'} aria-hidden="true">
      {initials(name)}
    </span>
  );
}

/**
 * The thumbnail URL of each tile's product, by item: catalog rows carry `image_version`; quick keys and the recent and
 * frequent lists do not, so they borrow it from the catalog rows of the same item.
 */
export function tilePhotos(catalog: Row[]) {
  const versions = new Map<string, unknown>();
  for (const row of catalog)
    if (row.item_id && row.image_version != null) versions.set(text(row.item_id), row.image_version);
  return (rows: Row[]) => {
    for (const row of rows) {
      if (!row.item_id) continue;
      const version = row.image_version ?? versions.get(text(row.item_id));
      if (version != null) return itemImageUrl(row.item_id, version, 'thumb');
    }
    return '';
  };
}
