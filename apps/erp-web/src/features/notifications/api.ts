import type { Value } from '../../lib/api';
import { text } from '../../lib/format';
import { englishText } from '../i18n/catalog';
import type { Translate } from '../i18n/LocaleProvider';
import type { ShopText } from '../i18n/shop/keys';

/** V124 notifications centre: shapes of `GET /api/admin/notifications` and its sections. */
export type ChannelStatus = {
  channel: string;
  provider: string;
  ready: boolean;
  development: boolean;
  detail: string;
};

export type NotificationSettings = {
  shop: string;
  senderName: string | null;
  smsSenderId: string | null;
  defaultSmsSenderId: string | null;
  replyTo: string | null;
  defaultLanguage: string;
  ownerPhone: string | null;
  ownerEmail: string | null;
  summaryTime: string;
  reminderTime: string;
  smsHourlyLimit: number;
  whatsappHourlyLimit: number;
  emailHourlyLimit: number;
  version: number;
};

export type NotificationEvent = {
  key: string;
  label: string;
  description: string;
  audience: 'CUSTOMER' | 'OWNER' | 'ACCOUNT' | 'TEST';
  toggleable: boolean;
  channels: string[];
  formats: string[];
  enabled: string[];
  variables: string[];
};

export type Overview = {
  channels: ChannelStatus[];
  devInbox: boolean;
  settings: NotificationSettings;
  events: NotificationEvent[];
  languages: { code: string; label: string }[];
  last24h: { sent: number; failed: number; waiting: number; skipped: number };
};

export type TemplateRow = {
  event: string;
  format: 'TEXT' | 'EMAIL';
  language: string;
  custom: boolean;
  subject: string | null;
  body: string;
  whatsappTemplate: string | null;
  defaultSubject: string | null;
  defaultBody: string;
};

export type SmsSize = { characters: number; unicode: boolean; segments: number };

export type Preview = {
  subject: string | null;
  body: string;
  sms: SmsSize | null;
  variables: string[];
  problem: string | null;
};

export const CHANNEL_LABELS: Record<string, ShopText> = { SMS: 'SMS', WHATSAPP: 'WhatsApp', EMAIL: 'E-mail' };
export const LANGUAGES: { code: string; label: ShopText }[] = [
  { code: 'en', label: 'English' },
  { code: 'si', label: 'Sinhala' },
  { code: 'ta', label: 'Tamil' },
];
export const STATUSES = ['QUEUED', 'RETRYING', 'SENT', 'FAILED', 'SKIPPED'] as const;

type Tone = 'green' | 'amber' | 'red' | 'blue' | 'gray';
const STATUS: Record<string, { label: ShopText; tone: Tone }> = {
  QUEUED: { label: 'Waiting', tone: 'blue' },
  RETRYING: { label: 'Retrying', tone: 'amber' },
  SENT: { label: 'Sent', tone: 'green' },
  FAILED: { label: 'Failed', tone: 'red' },
  SKIPPED: { label: 'Not sent', tone: 'gray' },
};

const REASONS: Record<string, ShopText> = {
  OPTED_OUT: 'The customer asked not to receive messages',
  NO_RECIPIENT: 'No mobile number or e-mail address',
  INVALID_ADDRESS: 'Not a mobile number or e-mail address that can receive messages',
  NOT_CONFIGURED: 'This channel is not set up',
  RATE_LIMITED: 'The hourly limit stayed full for a day',
  AUTH_FAILED: 'The provider refused the credentials',
  REJECTED: 'The provider refused the message',
  TIMEOUT: 'The provider did not answer in time',
  NETWORK: 'The provider could not be reached',
  TLS_FAILED: 'A secure connection to the provider failed',
  TLS_UNAVAILABLE: 'The provider does not offer a secure connection',
  CONFIG: 'The provider settings are incomplete',
  INTERRUPTED: 'Sending was interrupted',
};

export const channelLabel = (channel: unknown, t: Translate = englishText) =>
  CHANNEL_LABELS[text(channel)] ? t(CHANNEL_LABELS[text(channel)]) : text(channel);

export function statusTone(status: unknown, t: Translate = englishText): { label: string; tone: Tone } {
  const known = STATUS[text(status)];
  return known ? { label: t(known.label), tone: known.tone } : { label: text(status) || '—', tone: 'gray' };
}

/** A delivery outcome code in words, e.g. `HTTP_503` -> "The provider answered with error 503". */
export function reasonLabel(code: unknown, t: Translate = englishText): string {
  const value = text(code);
  if (!value) return '';
  if (REASONS[value]) return t(REASONS[value]);
  const http = /^(HTTP|SMTP)_(\d{3})$/.exec(value);
  if (http) return t('The provider answered with error {code}', { code: http[2] });
  return value.charAt(0) + value.slice(1).toLowerCase().replaceAll('_', ' ');
}

/** "1 SMS · 64 characters" or "2 SMS (Sinhala/Tamil letters) · 90 characters". */
export function smsInfo(size: SmsSize | null | undefined, t: Translate = englishText): string {
  if (!size) return '';
  const parts = size.unicode
    ? t('{count} SMS (Sinhala/Tamil letters)', { count: size.segments })
    : t('{count} SMS', { count: size.segments });
  return `${parts} · ${t('{count} characters', { count: size.characters })}`;
}

/**
 * The international form of a Sri Lankan or international number (`077 123 4567` -> `+94771234567`), or null. Mirrors
 * the server's `Addresses.phone`, which stays the authority.
 */
export function normalisePhone(raw: string): string | null {
  let value = raw.trim().replace(/[\s\-().]/g, '');
  if (!value) return null;
  if (value.startsWith('00')) value = '+' + value.slice(2);
  if (value.startsWith('+')) {
    if (!/^\+[1-9]\d{6,14}$/.test(value)) return null;
    if (value.startsWith('+94') && value.length !== 12) return null;
    return value;
  }
  if (!/^\d+$/.test(value)) return null;
  if (value.length === 11 && value.startsWith('94')) return '+' + value;
  if (value.length === 10 && value.startsWith('0')) return '+94' + value.slice(1);
  if (value.length === 9 && !value.startsWith('0')) return '+94' + value;
  return null;
}

/** Why a number cannot receive SMS or WhatsApp, or '' when it can (a Sri Lankan number must be a 07X mobile). */
export function mobileProblem(raw: string, t: Translate = englishText): string {
  if (!raw.trim()) return t('Enter the customer’s mobile number.');
  const phone = normalisePhone(raw);
  if (!phone) return t('Enter a phone number such as 077 123 4567.');
  if (phone.startsWith('+94') && !phone.startsWith('+947'))
    return t('Enter a mobile number (07X) for SMS and WhatsApp.');
  return '';
}

/** `HH:mm` within the day. */
const TIME = /^([01]\d|2[0-3]):[0-5]\d$/;

/** The first problem with the settings form, or ''. */
export function settingsProblem(form: Record<string, string>): string {
  const sender = form.smsSenderId?.trim() ?? '';
  if (sender && !/^[A-Za-z0-9][A-Za-z0-9 .-]{0,10}$/.test(sender))
    return 'The SMS sender ID has at most 11 letters, digits, spaces, dots or dashes.';
  if (form.ownerPhone?.trim() && mobileProblem(form.ownerPhone))
    return 'The owner’s number must be a mobile number (07X) for SMS and WhatsApp.';
  if (form.ownerEmail?.trim() && !/^[^\s@]+@[^\s@]+\.[^\s@]+$/.test(form.ownerEmail.trim()))
    return 'Enter the owner’s e-mail address, such as owner@example.lk.';
  if (form.replyTo?.trim() && !/^[^\s@]+@[^\s@]+\.[^\s@]+$/.test(form.replyTo.trim()))
    return 'Enter the reply-to e-mail address, such as shop@example.lk.';
  if (!TIME.test(form.summaryTime ?? '')) return 'Choose the time of the end-of-day summary.';
  if (!TIME.test(form.reminderTime ?? '')) return 'Choose the time of the pickup reminders.';
  for (const [name, label] of [
    ['smsHourlyLimit', 'SMS'],
    ['whatsappHourlyLimit', 'WhatsApp'],
    ['emailHourlyLimit', 'e-mail'],
  ]) {
    const n = Number(form[name]);
    if (!Number.isInteger(n) || n < 1 || n > 10000)
      return `The ${label} hourly limit is a whole number from 1 to 10,000.`;
  }
  return '';
}

const blank = (value: string | undefined) => (value?.trim() ? value.trim() : null);

/** The `POST /admin/notifications/settings` body from the form's values. */
export function settingsBody(form: Record<string, string>, version: number) {
  return {
    senderName: blank(form.senderName),
    smsSenderId: blank(form.smsSenderId),
    replyTo: blank(form.replyTo),
    defaultLanguage: form.defaultLanguage || 'en',
    ownerPhone: blank(form.ownerPhone),
    ownerEmail: blank(form.ownerEmail),
    summaryTime: form.summaryTime,
    reminderTime: form.reminderTime,
    smsHourlyLimit: Number(form.smsHourlyLimit),
    whatsappHourlyLimit: Number(form.whatsappHourlyLimit),
    emailHourlyLimit: Number(form.emailHourlyLimit),
    version,
  };
}

export type LogFilters = {
  status: string;
  channel: string;
  event: string;
  q: string;
  from: string;
  to: string;
};
export const NO_FILTERS: LogFilters = { status: '', channel: '', event: '', q: '', from: '', to: '' };

/** The delivery log's query values: only the filters that are set. */
export function logQuery(filters: LogFilters, limit = 50): Record<string, string | number> {
  const out: Record<string, string | number> = { limit };
  for (const [key, value] of Object.entries(filters)) if (value.trim()) out[key] = value.trim();
  return out;
}

export const filtered = (filters: LogFilters) => Object.values(filters).some((value) => value.trim() !== '');

/** Where a message came from: "Order CK-000123", "Receipt R-1", "Test". */
export function sourceLabel(
  type: Value | undefined,
  ref: Value | undefined,
  t: Translate = englishText,
): string {
  const reference = text(ref);
  const kind: Record<string, ShopText> = {
    POS_PICKUP: 'Order',
    POS_SALE: 'Receipt',
    POS_COD_DELIVERY: 'Delivery',
    POS_BANK_TRANSFER: 'Transfer',
    DAILY_SUMMARY: 'Summary',
    TEST: 'Test',
    ACCOUNT: 'Account',
  };
  const label = kind[text(type)] ? t(kind[text(type)]) : '';
  return [label, reference].filter(Boolean).join(' ') || '—';
}
