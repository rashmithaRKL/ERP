export const locales = ['en-LK', 'si-LK'] as const;
export type Locale = (typeof locales)[number];

export const defaultLocale: Locale = 'en-LK';
export const localeNames: Record<Locale, string> = { 'en-LK': 'English', 'si-LK': 'සිංහල' };
export const localeStorageKey = 'dex-locale';

export function resolveLocale(value: unknown): Locale {
  return locales.find((locale) => locale === value) ?? defaultLocale;
}

export function readLocale(): Locale {
  try {
    return resolveLocale(localStorage.getItem(localeStorageKey));
  } catch {
    return defaultLocale;
  }
}

export function persistLocale(locale: Locale) {
  try {
    localStorage.setItem(localeStorageKey, locale);
  } catch {
    // The provider still uses the new preference for the current session.
  }
}

/** Formats a display count or quantity. Financial values continue to use the existing money formatter. */
export function formatLocaleNumber(locale: Locale, value: number, maximumFractionDigits = 0): string {
  return Number.isFinite(value) ? value.toLocaleString(locale, { maximumFractionDigits }) : '—';
}

/** Formats a business date or an instant in the unchanged Asia/Colombo business timezone. */
export function formatLocaleDate(locale: Locale, value: Date | string | null | undefined): string {
  if (!value) return '—';
  const dateOnly = typeof value === 'string' && /^\d{4}-\d{2}-\d{2}$/.test(value);
  if (typeof value === 'string' && !dateOnly && !/T.*(?:Z|[+-]\d{2}:\d{2})$/i.test(value)) return '—';
  const date = typeof value === 'string' ? new Date(value) : value;
  if (Number.isNaN(date.getTime()) || (dateOnly && date.toISOString().slice(0, 10) !== value)) return '—';
  return date.toLocaleDateString(locale, { dateStyle: 'medium', timeZone: 'Asia/Colombo' });
}
