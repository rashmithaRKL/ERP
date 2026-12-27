import { useState } from 'react';
import { Building2 } from 'lucide-react';
import { request } from '../lib/api';
import type { User } from '../lib/api';
import { companyLabel, switchableCompanies } from './companies';
import './companySwitcher.css';
import { useLocale } from '../features/i18n/LocaleProvider';

/**
 * MB-28a: the company of the session, switchable without signing in again (`POST /api/auth/company`). Shown only to a
 * user with more than one company membership. After the switch the page reloads, so every list, the workspace snapshot
 * and the role-based navigation come from the new company.
 */
export function CompanySwitcher({ user, notify }: { user: User; notify: (message: string) => void }) {
  const { t } = useLocale();
  const [busy, setBusy] = useState(false);
  const companies = switchableCompanies(user);
  if (!companies.length) return null;
  return (
    <label className="company-switcher" title={t('Switch company')}>
      <Building2 size={15} aria-hidden />
      <select
        aria-label={t('Company')}
        value={user.company?.id ?? ''}
        disabled={busy}
        onChange={async (event) => {
          setBusy(true);
          try {
            await request('/auth/company', { company: event.target.value });
            window.location.reload();
          } catch (error) {
            notify(error instanceof Error ? error.message : t('The company could not be switched.'));
            setBusy(false);
          }
        }}
      >
        {companies.map((company) => (
          <option key={company.id} value={company.id}>
            {companyLabel(company)}
          </option>
        ))}
      </select>
    </label>
  );
}
