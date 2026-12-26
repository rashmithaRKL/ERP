/**
 * V131 online cake orders: the sums and dates the order page shows. The server prices every quote and request itself
 * (`CakePricing`, `CakeDates` in services/erp-api); these are the same rules, so the page can show the price as the
 * customer chooses and the server's price matches it.
 */

export const GROUPS = ['sizes', 'shapes', 'flavours', 'fillings', 'icings'] as const;
export type Group = (typeof GROUPS)[number];

export type OptionRow = {
  code: string;
  label: string;
  price?: string | number;
  extra?: string | number;
  colour?: string;
  /** A size's quantity of the cake's linked item (the bake plan counts it); 1 when not given. */
  quantity?: string | number;
};
export type Options = Partial<Record<Group, OptionRow[]>>;

/** What the customer chose: an option code per group, and the message on the cake. */
export type Choice = Partial<Record<Group, string>> & { message?: string };

export type QuotePart = { group: Group; code: string; label: string; amount: number; colour?: string };
export type Quote = { parts: QuotePart[]; message: number; total: number };

/** Amounts in cents, so sums are exact. */
export const cents = (value: unknown) => Math.round(Number(value ?? 0) * 100);
export const fromCents = (value: number) => value / 100;

/** The number of characters as the server counts them (code points, after trimming). */
export const messageLength = (message: string | undefined) => [...(message ?? '').trim()].length;

/** The groups the product offers a choice in, in the builder's order. */
export const groupsOf = (options: Options) => GROUPS.filter((group) => (options[group]?.length ?? 0) > 0);

/**
 * The price of a choice: the size's price, the chosen extras and the message price when there is a message. Returns
 * the first problem instead when a choice is missing, unknown or the message is too long (the server's own wording).
 */
export function quote(
  options: Options,
  choice: Choice,
  messagePrice: unknown,
  messageMax: number,
): { quote: Quote; problem: null } | { quote: null; problem: string } {
  const parts: QuotePart[] = [];
  let total = 0;
  for (const group of GROUPS) {
    const list = options[group] ?? [];
    const wanted = choice[group]?.trim().toUpperCase() ?? '';
    if (!list.length) continue;
    if (!wanted) return { quote: null, problem: `Choose the ${singular(group)}` };
    const found = list.find((row) => row.code.toUpperCase() === wanted);
    if (!found) return { quote: null, problem: `That ${singular(group)} is not on the price list` };
    const amount = cents(group === 'sizes' ? found.price : found.extra);
    parts.push({
      group,
      code: found.code,
      label: found.label,
      amount: fromCents(amount),
      ...(found.colour ? { colour: found.colour } : {}),
    });
    total += amount;
  }
  const length = messageLength(choice.message);
  if (length > messageMax)
    return {
      quote: null,
      problem:
        messageMax === 0
          ? 'This shop does not write messages on cakes'
          : `The message can be at most ${messageMax} characters`,
    };
  const message = length ? cents(messagePrice) : 0;
  total += message;
  return { quote: { parts, message: fromCents(message), total: fromCents(total) }, problem: null };
}

/** The deposit on a price: a percentage rounded half up to the cent, or the fixed amount; at least Rs. 1, at most the price. */
export function deposit(price: number, kind: string, percent: unknown, fixed: unknown): number {
  const priceCents = cents(price);
  const amount =
    kind === 'FIXED'
      ? cents(fixed)
      : Math.floor((priceCents * Math.round(Number(percent ?? 0) * 100) + 5000) / 10000);
  return fromCents(Math.min(Math.max(amount, 100), priceCents));
}

function singular(group: Group) {
  return group === 'sizes'
    ? 'size'
    : group === 'shapes'
      ? 'shape'
      : group === 'flavours'
        ? 'flavour'
        : group === 'fillings'
          ? 'filling'
          : 'icing colour';
}

// ------------------------------------------------------------------ pickup dates

/** The shop's order rules as `POST /public/cake-portal/shop` returns them (Asia/Colombo wall-clock times). */
export type Rules = {
  today: string;
  now: string;
  lead_days: number;
  max_days_ahead: number;
  open_days: string;
  opens_at: string;
  closes_at: string;
  slot_minutes: number;
  min_hours: number;
  full_days: string[];
};

const DAY = 86_400_000;
const dayValue = (date: string) => Date.UTC(+date.slice(0, 4), +date.slice(5, 7) - 1, +date.slice(8, 10));
const isoDate = (value: number) => new Date(value).toISOString().slice(0, 10);
const minutesOf = (time: string) => +time.slice(0, 2) * 60 + +time.slice(3, 5);
const timeOf = (minutes: number) =>
  `${String(Math.floor(minutes / 60)).padStart(2, '0')}:${String(minutes % 60).padStart(2, '0')}`;
/** Minutes since 1970 of a local date and time, for comparisons only. */
const stamp = (date: string, time: string) => dayValue(date) / 60_000 + minutesOf(time);

export const addDays = (date: string, days: number) => isoDate(dayValue(date) + days * DAY);
/** ISO weekday: 1 Monday to 7 Sunday. */
export const weekday = (date: string) => new Date(dayValue(date)).getUTCDay() || 7;
export const isOpen = (rules: Rules, date: string) => rules.open_days.includes(String(weekday(date)));

/** The pickup times of a day on the slot grid, from opening to closing time, at least `min_hours` from now. */
export function slots(rules: Rules, date: string): string[] {
  const out: string[] = [];
  const soonest = stamp(rules.now.slice(0, 10), rules.now.slice(11, 16)) + rules.min_hours * 60;
  for (let t = minutesOf(rules.opens_at); t <= minutesOf(rules.closes_at); t += rules.slot_minutes) {
    if (t >= 24 * 60) break;
    if (stamp(date, timeOf(t)) >= soonest) out.push(timeOf(t));
  }
  return out;
}

/** The days a cake with this lead time can be picked up: opening days with a time left that are not fully booked. */
export function pickupDays(rules: Rules, lead: number | null | undefined): string[] {
  const out: string[] = [];
  const first = addDays(rules.today, lead ?? rules.lead_days);
  const last = addDays(rules.today, rules.max_days_ahead);
  for (let d = first; d <= last; d = addDays(d, 1))
    if (isOpen(rules, d) && !rules.full_days.includes(d) && slots(rules, d).length) out.push(d);
  return out;
}

// ------------------------------------------------------------------ the customer's details and links

/** A Sri Lankan mobile number (07X XXX XXXX or +94 7X XXX XXXX): its +94 form, or null. */
export function mobile(raw: string): string | null {
  const digits = raw.replace(/[\s().-]/g, '');
  const match = /^(?:\+94|0094|94|0)(7\d{8})$/.exec(digits);
  return match ? `+94${match[1]}` : null;
}

export const validEmail = (raw: string) => /^[^\s@]+@[^\s@]+\.[^\s@]{2,}$/.test(raw.trim());

/** `Sat 27 Dec` in the page's language. */
export function dayLabel(date: string, language: string) {
  return new Date(dayValue(date)).toLocaleDateString(language === 'en' ? 'en-LK' : `${language}-LK`, {
    timeZone: 'UTC',
    weekday: 'short',
    day: 'numeric',
    month: 'short',
  });
}

export const rupees = (amount: unknown) =>
  `Rs. ${Number(amount ?? 0).toLocaleString('en-LK', { minimumFractionDigits: 2, maximumFractionDigits: 2 })}`;
