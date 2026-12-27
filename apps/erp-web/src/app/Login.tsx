import { useRef, useState } from 'react';
import type { FormEvent } from 'react';
import { useQuery } from '@tanstack/react-query';
import { ArrowRight, Factory, LoaderCircle } from 'lucide-react';
import { request, token } from '../lib/api';
import { browserTimeZone, FORGOT_PASSWORD_PATH } from '../features/account/account';
import { platformBrand } from '../features/branding/brand';
import { SignInBrand, SignInFoot } from '../features/branding/WorkspaceBrand';
import { LanguageSwitcher } from '../features/i18n/LanguageSwitcher';
import { DemoAccounts } from './DemoAccounts';
import type { AuthConfig, DemoAccount } from './DemoAccounts';
import { useLocale } from '../features/i18n/LocaleProvider';

/**
 * Sign-in screen, shown by the App gate when there is no session: in every deployment, and in the demo after a
 * sign-out (`/sign-in`). The demo panel appears only when the server opted in to sample accounts or personas; a link
 * shared with clients shows the bare form.
 */
export function Login({ onSuccess }: { onSuccess: () => void }) {
  const { t } = useLocale();
  const [error, setError] = useState('');
  const [pending, setPending] = useState(false);
  const form = useRef<HTMLFormElement>(null);
  const config = useQuery({
    queryKey: ['auth-config'],
    queryFn: () => request<AuthConfig>('/auth/config'),
    staleTime: Infinity,
  });
  function use(account: DemoAccount) {
    const fields = form.current?.elements;
    const email = fields?.namedItem('email');
    const password = fields?.namedItem('password');
    if (email instanceof HTMLInputElement) email.value = account.email;
    if (password instanceof HTMLInputElement) {
      password.value = account.password;
      password.focus();
    }
  }
  const accounts = config.data?.demoAccounts ?? [];
  const personas = !!config.data?.demoPersonas;
  async function submit(e: FormEvent<HTMLFormElement>) {
    e.preventDefault();
    setPending(true);
    setError('');
    try {
      const values = new FormData(e.currentTarget);
      // V129: the device list says where a sign-in was ("Colombo") from the browser's time zone.
      const zone = browserTimeZone();
      if (zone) values.set('timeZone', zone);
      const c = await fetch('/api/auth/csrf').then((r) => r.json());
      const res = await fetch('/api/auth/login', {
        method: 'POST',
        headers: { [c.headerName]: c.token },
        body: new URLSearchParams(values as unknown as Record<string, string>),
      });
      if (!res.ok) throw new Error((await res.json()).message);
      await token();
      onSuccess();
    } catch (e) {
      setError((e as Error).message);
    } finally {
      setPending(false);
    }
  }
  return (
    <div className="login-page">
      <div className="login-story">
        <SignInBrand brand={platformBrand} />
        <div>
          <span className="eyebrow">{t('BUILT FOR THE FACTORY FLOOR')}</span>
          <h1>
            {t('Better visibility.')}
            <br />
            {t('Smoother production.')}
          </h1>
          <p>
            {t('From the first raw material to the final delivery.')}
            <br />
            {t('Bring your entire manufacturing operation together.')}
          </p>
        </div>
        <SignInFoot brand={platformBrand} />
      </div>
      <div className="login-form">
        <LanguageSwitcher compact />
        <Factory size={30} />
        <h2>{t('Welcome to your workspace')}</h2>
        <p>{t('Sign in to keep your factory moving.')}</p>
        <form ref={form} onSubmit={submit}>
          <label className="field">
            <span>{t('Work email')}</span>
            <input name="email" type="email" autoComplete="username" required />
          </label>
          <label className="field">
            <span>{t('Password')}</span>
            <input name="password" type="password" autoComplete="current-password" required />
          </label>
          {error && (
            <div className="form-error" role="alert">
              {error}
            </div>
          )}
          <button className="button primary" disabled={pending}>
            {pending && <LoaderCircle className="spin" size={16} />}
            {t('Sign in')}
            <ArrowRight size={16} />
          </button>
        </form>
        <small>
          <a href={FORGOT_PASSWORD_PATH}>{t('Forgot password?')}</a>{' '}
          {t('Otherwise contact your company administrator for account assistance.')}
        </small>
        {config.data?.demo && (accounts.length > 0 || personas) && (
          <DemoAccounts accounts={accounts} personas={personas} onUse={use} />
        )}
      </div>
    </div>
  );
}
