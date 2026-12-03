import { useState } from 'react';
import { Copy } from 'lucide-react';
import { Overlay } from '../../components';
import type { AdminCredential } from './api';

export function TemporaryPassword({
  credential,
  onClose,
}: {
  credential: AdminCredential;
  onClose: () => void;
}) {
  const [copyMessage, setCopyMessage] = useState('');
  const { adminEmail, temporaryPassword } = credential;
  async function copy() {
    if (!temporaryPassword) return;
    try {
      await navigator.clipboard.writeText(temporaryPassword);
      setCopyMessage('Password copied.');
    } catch {
      setCopyMessage('Select and copy the password from the field.');
    }
  }
  return (
    <Overlay title="Administrator access" subtitle={adminEmail} onClose={onClose}>
      <div className="drawer-body platform-stack">
        {temporaryPassword ? (
          <>
            <p>
              Share this password securely with the first administrator. It is shown once and must be changed
              at sign-in.
            </p>
            <label className="field">
              <span>Temporary password</span>
              <input value={temporaryPassword} readOnly autoComplete="off" spellCheck={false} />
            </label>
            <div className="platform-actions">
              <button className="button secondary" onClick={() => void copy()}>
                <Copy size={15} aria-hidden="true" />
                Copy password
              </button>
              {copyMessage && <span role="status">{copyMessage}</span>}
            </div>
          </>
        ) : (
          <p>
            The original request succeeded. If the first administrator still needs access, open the workspace
            and reissue the temporary password.
          </p>
        )}
      </div>
      <div className="dialog-footer">
        <button className="button primary" onClick={onClose}>
          Done
        </button>
      </div>
    </Overlay>
  );
}
