import { DEVICE_KEYS, readDevice, writeDevice } from '../../lib/browserStorage';

export const locales = ['en-LK', 'si-LK', 'ta-LK'] as const;
export type Locale = (typeof locales)[number];

export const defaultLocale: Locale = 'en-LK';
export const localeNames: Record<Locale, string> = { 'en-LK': 'English', 'si-LK': 'සිංහල', 'ta-LK': 'தமிழ்' };
export const localeStorageKey = DEVICE_KEYS.locale;

export function resolveLocale(value: unknown): Locale {
  return locales.find((locale) => locale === value) ?? defaultLocale;
}

export function readLocale(): Locale {
  return resolveLocale(readDevice('locale'));
}

/** Storage can be blocked: the provider still uses the new preference for the current session. */
export function persistLocale(locale: Locale) {
  writeDevice('locale', locale);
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

/** V135: a date and time of an instant in Asia/Colombo ("27 Dec 2026, 14:05" in the locale's own words). */
export function formatLocaleDateTime(locale: Locale, value: Date | string | null | undefined): string {
  if (!value) return '—';
  if (typeof value === 'string' && !/T.*(?:Z|[+-]\d{2}:\d{2})$/i.test(value)) return '—';
  const date = typeof value === 'string' ? new Date(value) : value;
  if (Number.isNaN(date.getTime())) return '—';
  return date.toLocaleString(locale, {
    timeZone: 'Asia/Colombo',
    day: 'numeric',
    month: 'short',
    year: 'numeric',
    hour: '2-digit',
    minute: '2-digit',
    hourCycle: 'h23',
  });
}

/** V135: the language part of a locale, as the cake portal, receipts and notification templates name it. */
export const localeLanguage = (locale: Locale): 'en' | 'si' | 'ta' =>
  locale === 'si-LK' ? 'si' : locale === 'ta-LK' ? 'ta' : 'en';
