import { useQueryClient } from '@tanstack/react-query';
import { ArrowRight, KeyRound, LoaderCircle, LogOut } from 'lucide-react';
import { request, token } from '../../lib/api';
import type { Session } from '../../lib/api';
import { endBrowserSession } from '../../lib/browserStorage';
import { brandOf } from '../branding/brand';
import { SignInBrand, SignInFoot } from '../branding/WorkspaceBrand';
import { PASSWORD_MIN } from './api';
import { PasswordFields, usePasswordChange } from './PasswordFields';
import './admin.css';
import { useLocale } from '../i18n/LocaleProvider';

/**
 * Shown instead of the workspace while `user.mustChangePassword` is set (after an administrator reset or for a new
 * account): the API refuses everything else until the temporary password is replaced.
 */
export function ForcePasswordChange({ user, onDone }: { user: Session; onDone: () => void }) {
  const { t } = useLocale();
  const qc = useQueryClient();
  const { pending, error, submit } = usePasswordChange(user.email, onDone);
  const brand = brandOf(user);
  return (
    <div className="login-page">
      <div className="login-story">
        <SignInBrand brand={brand} />
        <div>
          <span className="eyebrow">{t('ONE MORE STEP')}</span>
          <h1>{t('Choose your own password.')}</h1>
          <p>
            {t('Your administrator issued a temporary password.')}
            <br />
            {user.tenant.name
              ? t('Replace it to open {workspace}.', { workspace: String(user.tenant.name) })
              : t('Replace it to open your workspace.')}
          </p>
        </div>
        <SignInFoot brand={brand} />
      </div>
      <div className="login-form">
        <KeyRound size={30} />
        <h2>{t('Set a new password')}</h2>
        <p>
          {t('Signed in as {email}. Use {count} or more characters; a short sentence works well.', {
            email: user.email,
            count: PASSWORD_MIN,
          })}
        </p>
        <form onSubmit={submit}>
          <input type="hidden" name="username" autoComplete="username" value={user.email} readOnly />
          <PasswordFields currentLabel={t('Temporary password')}>
            {error && (
              <div className="form-error" role="alert">
                {error}
              </div>
            )}
          </PasswordFields>
          <button className="button primary" disabled={pending}>
            {pending && <LoaderCircle className="spin" size={16} />}
            {t('Save and continue')}
            <ArrowRight size={16} />
          </button>
        </form>
        <button
          className="text-button"
          onClick={async () => {
            await request('/auth/logout', {});
            endBrowserSession(user);
            await token();
            qc.clear();
            window.location.reload();
          }}
        >
          <LogOut size={13} />
          {user.tenant.demo ? t('Restart demo session') : t('Sign out')}
        </button>
      </div>
    </div>
  );
}
