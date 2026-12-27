import { Languages } from 'lucide-react';
import { useLocale } from './LocaleProvider';
import { localeNames, locales } from './locale';

/**
 * V135: English, Sinhala and Tamil as three buttons, each in its own script, on the sign-in screen and in the profile
 * menu. The choice is kept on this device so the till opens in the cashier's language next time.
 */
export function LanguageSwitcher({ compact = false }: { compact?: boolean }) {
  const { locale, setLocale, t } = useLocale();
  return (
    <div
      className={`language-switch${compact ? ' compact' : ''}`}
      role="group"
      aria-label={t('settings.language')}
    >
      {!compact && <Languages size={15} aria-hidden="true" />}
      {locales.map((code) => (
        <button
          key={code}
          type="button"
          lang={code}
          aria-pressed={locale === code}
          onClick={() => setLocale(code)}
        >
          {localeNames[code]}
        </button>
      ))}
    </div>
  );
}
