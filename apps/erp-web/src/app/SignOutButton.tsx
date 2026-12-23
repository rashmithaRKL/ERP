import { useState } from 'react';
import { LoaderCircle, LogOut } from 'lucide-react';
import { useLocale } from '../features/i18n/LocaleProvider';
import type { Session } from '../lib/api';
import { signOut } from './signOut';

/** The header's Sign out (also in the demo): ends the session and opens the sign-in page. */
export function SignOutButton({ user, onError }: { user: Session; onError: (message: string) => void }) {
  const { t } = useLocale();
  const [pending, setPending] = useState(false);
  return (
    <button
      type="button"
      className="button secondary small sign-out-button"
      aria-label={t('shell.signOut')}
      title={t('shell.signOut')}
      disabled={pending}
      onClick={() => {
        setPending(true);
        signOut(user).catch((e: Error) => {
          setPending(false);
          onError(e.message);
        });
      }}
    >
      {pending ? <LoaderCircle className="spin" size={15} /> : <LogOut size={15} aria-hidden="true" />}
      <span>{t('shell.signOut')}</span>
    </button>
  );
}
