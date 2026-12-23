import { useRef, useState } from 'react';
import type { FormEvent } from 'react';
import { request } from '../../lib/api';
import { newRequestKey } from '../../lib/idempotency';
import { defaultAccent } from './branding';
import type { WorkspaceAppearance } from './branding';
import './branding.css';

export function BrandingForm({
  appearance,
  endpoint,
  blocked,
  onSaved,
  send = request,
}: {
  appearance: WorkspaceAppearance;
  endpoint: string;
  blocked?: string;
  onSaved: () => Promise<unknown>;
  /** The request function; the operator console passes its step-up aware `operatorRequest`. */
  send?: (url: string, body: unknown, key: string) => Promise<unknown>;
}) {
  const [color, setColor] = useState(appearance.accentColor ?? defaultAccent);
  const [removeLogo, setRemoveLogo] = useState(false);
  const [pending, setPending] = useState(false);
  const [feedback, setFeedback] = useState<{ message: string; error?: boolean }>();
  const fileInput = useRef<HTMLInputElement>(null);
  const pendingRequest = useRef<{ payload: string; key: string } | undefined>(undefined);

  async function save(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    const file = fileInput.current?.files?.[0];
    setPending(true);
    setFeedback(undefined);
    try {
      const logo = removeLogo ? null : file ? await readLogo(file) : appearance.logo;
      const style = { accentColor: color === defaultAccent ? null : color, logo };
      const payload = JSON.stringify(style);
      const key = pendingRequest.current?.payload === payload ? pendingRequest.current.key : newRequestKey();
      pendingRequest.current = { payload, key };
      await send(endpoint, style, key);
      await onSaved();
      pendingRequest.current = undefined;
      if (fileInput.current) fileInput.current.value = '';
      setRemoveLogo(false);
      setFeedback({ message: 'Workspace appearance saved.' });
    } catch (error) {
      setFeedback({ message: (error as Error).message, error: true });
    } finally {
      setPending(false);
    }
  }

  return (
    <form className="branding-form" onSubmit={(event) => void save(event)}>
      <fieldset disabled={pending || !!blocked}>
        <legend className="sr-only">Workspace appearance</legend>
        <div className="branding-color">
          <label className="field">
            <span>Accent color</span>
            <input type="color" value={color} onChange={(event) => setColor(event.currentTarget.value)} />
          </label>
          <button type="button" className="button secondary small" onClick={() => setColor(defaultAccent)}>
            Use default color
          </button>
        </div>
        {appearance.logo && !removeLogo && (
          <img className="branding-preview" src={appearance.logo} alt="Current workspace logo" />
        )}
        <label className="field">
          <span>Workspace logo</span>
          <input
            ref={fileInput}
            type="file"
            accept="image/png,image/jpeg"
            disabled={removeLogo}
            aria-describedby="branding-logo-format"
          />
          <em id="branding-logo-format">PNG or JPEG up to 192 KB and 1024 × 1024 pixels.</em>
        </label>
        {appearance.logo && (
          <label className="branding-remove">
            <input
              type="checkbox"
              checked={removeLogo}
              onChange={(event) => setRemoveLogo(event.target.checked)}
            />
            Remove the current logo
          </label>
        )}
        <button type="submit" className="button primary small">
          {pending ? 'Saving…' : 'Save appearance'}
        </button>
      </fieldset>
      {blocked && <p className="readonly-note">{blocked}</p>}
      {feedback && (
        <p role={feedback.error ? 'alert' : 'status'} className={feedback.error ? 'form-error' : 'muted'}>
          {feedback.message}
        </p>
      )}
    </form>
  );
}

function readLogo(file: File): Promise<string> {
  if (!['image/png', 'image/jpeg'].includes(file.type) || file.size > 192 * 1024) {
    return Promise.reject(new Error('Choose a PNG or JPEG image no larger than 192 KB.'));
  }
  return new Promise((resolve, reject) => {
    const reader = new FileReader();
    reader.onload = () => resolve(String(reader.result));
    reader.onerror = () => reject(new Error('Could not open the logo file.'));
    reader.readAsDataURL(file);
  });
}
