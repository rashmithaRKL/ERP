import { useState } from 'react';
import { Layers } from 'lucide-react';
import type { User } from '../../lib/api';
import { ROLE_LABELS } from '../admin/api';
import { otherWorkspaces, switchWorkspace } from './account';
import '../../app/companySwitcher.css';
import { useLocale } from '../i18n/LocaleProvider';

/**
 * V129 (MB-2a): the workspace of the session, for a person who belongs to more than one. The switch keeps the sign-in
 * (a new session id, the same device entry) and reloads the page, so nothing of the previous workspace stays on screen.
 * It complements the company switcher (V121), which changes the company inside one workspace.
 */
export function WorkspaceSwitcher({ user, notify }: { user: User; notify: (message: string) => void }) {
  const { t } = useLocale();
  const [busy, setBusy] = useState(false);
  if (!otherWorkspaces(user).length) return null;
  const workspaces = user.workspaces ?? [];
  return (
    <label className="company-switcher" title={t('Switch workspace')}>
      <Layers size={15} aria-hidden />
      <select
        aria-label={t('Workspace')}
        value={workspaces.find((workspace) => workspace.current)?.id ?? ''}
        disabled={busy}
        onChange={async (event) => {
          setBusy(true);
          try {
            await switchWorkspace(event.target.value);
            window.location.assign('/');
          } catch (error) {
            notify(error instanceof Error ? error.message : t('The workspace could not be switched.'));
            setBusy(false);
          }
        }}
      >
        {workspaces.map((workspace) => (
          <option key={workspace.id} value={workspace.id}>
            {workspace.name} · {ROLE_LABELS[workspace.role] ?? workspace.role}
          </option>
        ))}
      </select>
    </label>
  );
}
