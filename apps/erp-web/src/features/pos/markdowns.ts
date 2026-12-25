import { centsToDecimal, toCents } from '../accounting/cents';
import type { Value } from '../../lib/api';
import { text } from '../../lib/format';
import type { Rec } from './api';
import { fromMicros, validQuantity } from './cart';
import type { Cart } from './cart';
import { estimateSale, percentOf } from './sale';

/**
 * V128 markdowns at the till. Online, the server prices them into the line's discount and the quote line carries
 * `markdown {label, …}`. Offline, the pack carries the evening rules and the day-old units, and the till gives the same
 * markdown inside the line's `discountAmount`; the import treats it as an allowance, so only the cashier's own discount
 * is held to the register's limit.
 */

export type PackMarkdowns = {
  evening: {
    item_id: string;
    /** The item's base unit: the only unit marked down offline. */
    uom?: string | null;
    rule_id: string;
    name: string;
    percent: Value;
    starts_at: string | null;
    ends_at: string | null;
  }[];
  day_old: {
    item_id: string;
    uom?: string | null;
    rule_id: string;
    percent: Value;
    quantity: Value;
    starts_at: string | null;
    ends_at: string | null;
  }[];
};

/** A line's markdown: its amount in cents and the label the cashier sees ("Evening bread −30%"). */
export type LineMarkdown = { amount: bigint; label: string };

/** The markdown label of a quote line (online), or ''. */
export function markdownLabel(line: Rec | undefined): string {
  const markdown = line?.markdown as unknown as { label?: string } | null | undefined;
  return text(markdown?.label);
}

/** The till's time of day in Sri Lanka (`HH:mm`), the clock the markdown windows use. */
export function colomboTime(at: Date): string {
  return new Intl.DateTimeFormat('en-GB', {
    timeZone: 'Asia/Colombo',
    hour: '2-digit',
    minute: '2-digit',
    hourCycle: 'h23',
  }).format(at);
}

const inWindow = (time: string, starts: string | null, ends: string | null) =>
  !starts || (time >= starts.substring(0, 5) && (!ends || time < ends.substring(0, 5)));

const plain = (value: Value) => String(Number(value));

/**
 * Each cart line's markdown at `time`, as the server prices it: day-old units first (up to what the pack says is left,
 * counted down across the cart's lines; the larger of the day-old and evening percentages), then the evening rule on
 * the rest. Only lines in the item's base unit get one offline (the pack has no other unit factors); null elsewhere.
 */
export function offlineMarkdowns(cart: Cart, markdowns: PackMarkdowns | undefined, time: string) {
  const out: (LineMarkdown | null)[] = cart.lines.map(() => null);
  if (!markdowns || (!markdowns.evening.length && !markdowns.day_old.length)) return out;
  const estimate = estimateSale(cart);
  const left = new Map<string, bigint>();
  for (const d of markdowns.day_old) left.set(d.item_id, validQuantity(text(d.quantity)) ?? 0n);
  cart.lines.forEach((line, index) => {
    const gross = estimate.lines[index];
    const base = validQuantity(line.quantity);
    if (!line.itemId || gross === null || gross <= 0n || base === null) return;
    const rule = markdowns.evening.find((e) => e.item_id === line.itemId);
    const day = markdowns.day_old.find((d) => d.item_id === line.itemId);
    const uom = rule?.uom ?? day?.uom;
    if (line.unit && line.unit !== uom) return;
    const evening = rule && inWindow(time, rule.starts_at, rule.ends_at) ? rule : null;
    let dayQty = 0n;
    let dayPct = 0n;
    if (day && inWindow(time, day.starts_at, day.ends_at)) {
      const remaining = left.get(line.itemId) ?? 0n;
      dayQty = remaining < base ? remaining : base;
      if (dayQty < 0n) dayQty = 0n;
      left.set(line.itemId, remaining - dayQty);
      dayPct = toCents(text(day.percent)) ?? 0n;
      const over = evening ? (toCents(text(evening.percent)) ?? 0n) : 0n;
      if (over > dayPct) dayPct = over;
    }
    const eveningQty = evening ? base - dayQty : 0n;
    const eveningPct = evening ? (toCents(text(evening.percent)) ?? 0n) : 0n;
    if (dayQty <= 0n && eveningQty <= 0n) return;
    // Percentages in hundredths and quantities in millionths: amount = gross × Σ(qty × pct) / (base × 100).
    let weighted = 0n;
    if (dayQty > 0n) weighted += dayQty * dayPct;
    if (eveningQty > 0n) weighted += eveningQty * eveningPct;
    const divisor = base * 10000n;
    let amount = (gross * weighted + divisor / 2n) / divisor;
    if (amount > gross) amount = gross;
    if (amount <= 0n) return;
    const both = dayQty > 0n && eveningQty > 0n;
    const part = both || dayQty < base;
    const labels: string[] = [];
    if (dayQty > 0n)
      labels.push(`Day-old −${plain(centsToDecimal(dayPct))}%${part ? ` ×${fromMicros(dayQty)}` : ''}`);
    if (evening && eveningQty > 0n)
      labels.push(`${evening.name} −${plain(evening.percent)}%${both ? ` ×${fromMicros(eveningQty)}` : ''}`);
    out[index] = { amount, label: labels.join(' · ') };
  });
  return out;
}

/**
 * The cart as the offline till sells it: each marked-down line's markdown and the cashier's own discount (a percentage
 * of what is left after the markdown, as online) folded into one `discountAmount`.
 */
export function withMarkdowns(cart: Cart, markdowns: (LineMarkdown | null)[]): Cart {
  if (!markdowns.some(Boolean)) return cart;
  const estimate = estimateSale(cart);
  return {
    ...cart,
    lines: cart.lines.map((line, index) => {
      const md = markdowns[index];
      const gross = estimate.lines[index];
      if (!md || gross === null) return line;
      let keyed = 0n;
      if (line.discountPct) keyed = percentOf(gross - md.amount, line.discountPct) ?? 0n;
      else if (line.discountAmount) keyed = toCents(line.discountAmount) ?? 0n;
      return { ...line, discountPct: null, discountAmount: centsToDecimal(md.amount + keyed) };
    }),
  };
}
