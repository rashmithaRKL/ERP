import { useId, useRef, useState } from 'react';
import type { ChangeEvent, ReactNode } from 'react';
import { ImagePlus, RefreshCw, Trash2 } from 'lucide-react';
import { useWorkspace } from '../../app/workspace';
import { text } from '../../lib/format';
import type { ItemDetail } from './itemMaster';
import { IMAGE_ACCEPT, imageDataUrl, imageFileProblem, itemImageUrl } from './itemImage';
import { ProductMark } from './ProductMark';
import './item-image.css';

/**
 * MB-6g: a product photo chooser with a preview, choose or replace, and remove. A chosen file is checked (type by its
 * first bytes, at most 300 KB) before `onPick` receives it as a data URL.
 */
export function ImagePicker({
  src,
  alt,
  disabled = false,
  editable = true,
  onPick,
  onRemove,
  fallback,
}: {
  /** The photo shown (a URL or data URL), '' for none. */
  src: string;
  alt: string;
  disabled?: boolean;
  editable?: boolean;
  onPick: (dataUrl: string) => void;
  onRemove: () => void;
  fallback?: ReactNode;
}) {
  const input = useRef<HTMLInputElement>(null);
  const hint = useId();
  const [error, setError] = useState('');
  const [failed, setFailed] = useState('');

  async function choose(event: ChangeEvent<HTMLInputElement>) {
    const file = event.target.files?.[0];
    event.target.value = '';
    if (!file) return;
    const problem = await imageFileProblem(file);
    setError(problem);
    if (problem) return;
    try {
      onPick(await imageDataUrl(file));
    } catch (e) {
      setError((e as Error).message);
    }
  }

  const shown = src && failed !== src ? src : '';
  return (
    <div className="item-image-picker">
      <span className="item-image-preview">
        {shown ? (
          <img src={shown} alt={alt} onError={() => setFailed(src)} />
        ) : (
          (fallback ?? <ImagePlus size={22} aria-hidden="true" />)
        )}
      </span>
      {editable && (
        <span className="item-image-actions">
          <input
            ref={input}
            type="file"
            accept={IMAGE_ACCEPT}
            className="sr-only"
            tabIndex={-1}
            aria-label={src ? 'Replace product photo' : 'Choose product photo'}
            aria-describedby={hint}
            onChange={(event) => void choose(event)}
          />
          <button
            type="button"
            className="button secondary small"
            disabled={disabled}
            onClick={() => input.current?.click()}
          >
            {src ? <RefreshCw size={14} /> : <ImagePlus size={14} />}
            {src ? 'Replace photo' : 'Add photo'}
          </button>
          {src && (
            <button
              type="button"
              className="button secondary small"
              disabled={disabled}
              onClick={() => {
                setError('');
                onRemove();
              }}
            >
              <Trash2 size={14} />
              Remove photo
            </button>
          )}
          <em id={hint}>JPEG, PNG or WebP, up to 300 KB.</em>
        </span>
      )}
      {error && (
        <p className="form-error" role="alert">
          {error}
        </p>
      )}
    </div>
  );
}

/** A form field (FormDialog `type: 'image'`): posts the chosen photo as a data URL under `name`, or nothing. */
export function ImageField({ name, label }: { name: string; label: string }) {
  const [value, setValue] = useState('');
  return (
    <>
      <input type="hidden" name={name} value={value} />
      <ImagePicker src={value} alt={label} onPick={setValue} onRemove={() => setValue('')} />
    </>
  );
}

/** The item drawer's photo: shown to everyone, added, replaced and removed by item editors straight away. */
export function ItemPhotoSection({ data, editable }: { data: ItemDetail; editable: boolean }) {
  const { busy, mutate } = useWorkspace();
  const item = data.item;
  const version = item.image_version;
  const path = `/items/${text(item.id)}/image`;
  return (
    <div className="drawer-section">
      <h3>
        <span>Product photo</span>
      </h3>
      <ImagePicker
        src={itemImageUrl(item.id, version)}
        alt={text(item.name)}
        editable={editable}
        disabled={busy}
        fallback={<ProductMark kind={item.name} type={item.type} />}
        onPick={(image) => void mutate(path, { image, version: version ?? null })}
        onRemove={() => void mutate(`${path}/remove`, { version })}
      />
      {!editable && !version && <p className="item-image-note">No photo yet.</p>}
    </div>
  );
}
