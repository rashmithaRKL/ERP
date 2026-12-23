import { useState } from 'react';
import { Copy, TriangleAlert } from 'lucide-react';
import { Overlay } from '../../components';
import { activationUrl, formatExpiry } from '../activation/activation';
import { useLocale } from '../i18n/LocaleProvider';
import type { AdminActivation } from './api';

/**
 * Shows a newly issued activation link once (V97, MB-0g). The link is the only copy: the server keeps a hash, so
 * closing this dialog loses it and a replayed request answers `activation: null`.
 */
export function ActivationLink({
  access,
  onClose,
  origin,
}: {
  access: AdminActivation;
  onClose: () => void;
  /** Defaults to this page's origin; the link opens the same deployment. */
  origin?: string;
}) {
  const { locale } = useLocale();
  const [copyMessage, setCopyMessage] = useState('');
  const { adminEmail, activation } = access;
  const link = activation ? activationUrl(activation.path, origin ?? window.location.origin) : null;
  async function copy() {
    if (!link) return;
    try {
      await navigator.clipboard.writeText(link);
      setCopyMessage('Link copied.');
    } catch {
      setCopyMessage('Select and copy the link from the field.');
    }
  }
  return (
    <Overlay title="Administrator activation link" subtitle={adminEmail} onClose={onClose}>
      <div className="drawer-body platform-stack">
        {activation && link ? (
          <>
            <p>
              Give this link to {adminEmail} so they can choose their own password and sign in. You will not
              see it again after closing this window.
            </p>
            <label className="field">
              <span>Activation link</span>
              <input
                value={link}
                readOnly
                autoComplete="off"
                spellCheck={false}
                onFocus={(event) => event.currentTarget.select()}
              />
            </label>
            <div className="platform-actions">
              <button type="button" className="button secondary" onClick={() => void copy()}>
                <Copy size={15} aria-hidden="true" />
                Copy link
              </button>
              {copyMessage && <span role="status">{copyMessage}</span>}
            </div>
            <p className="platform-expiry">
              Expires <strong>{formatExpiry(locale, activation.expiresAt)}</strong> (your local time).
            </p>
            <div className="platform-warning" role="note">
              <TriangleAlert size={16} aria-hidden="true" />
              <p>
                Share it through a separate channel with the administrator, for example a phone message, not
                in the same email as the workspace address. It works once and expires in 24 hours. Anyone who
                opens it first can set the password. The client’s administrators see this change in their
                workspace’s attention list for 7 days.
              </p>
            </div>
          </>
        ) : (
          <p>
            The request was already completed, and its activation link is not shown again. If the first
            administrator still needs access, open the workspace and choose{' '}
            <strong>Issue new activation link</strong>; the earlier link then stops working.
          </p>
        )}
      </div>
      <div className="dialog-footer">
        <button type="button" className="button primary" onClick={onClose}>
          Done
        </button>
      </div>
    </Overlay>
  );
}
