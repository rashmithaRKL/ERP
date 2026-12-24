import { request } from '../../lib/api';
import type { Row } from '../../lib/api';
import { text } from '../../lib/format';
import type { LabelJob } from '../products/barcodeLabels';
import { formatProblem, normalizeSerial } from './serials';
import type { SerialFormat } from './serials';

/**
 * V122 unit barcodes (docs/api/API.md, "V122 unit barcodes"): every unit of a serial-tracked product carries its own
 * code, which is its V112 serial. Codes are scanned in one after another or generated (in-store EAN-13, prefix 29) for
 * the stock that has none; labels can be printed one, some or all at a time and each print is recorded; the till sells
 * each code once. Pure helpers here (tested), the panels in `UnitBarcodesPanel`, `UnitScanDialog`, `UnitLabelDialog`.
 */

export const UNIT_CODE_ROLES = {
  /** Scan in or generate codes (besides ADMIN). */
  add: ['WAREHOUSE'],
  /** Record printed labels (besides ADMIN). */
  print: ['WAREHOUSE', 'PLANNER'],
};

/** At most this many codes per add or generate command (one V112 registration). */
export const MAX_CODES = 500;
/** At most this many labels per print run and per "printed" command (as product labels). */
export const MAX_LABELS = 2000;

export type UnitCodeSummary = {
  total: number;
  statuses: Record<string, number>;
  not_printed: number;
  without_code: number;
  locations: { warehouse_id: string; warehouse_name: string; on_hand: number; without_code: number }[];
};

export type UnitCodePage = {
  item: Row;
  summary: UnitCodeSummary;
  items: Row[];
  next: string;
};

export const unitCodesPath = (itemId: string) => `/serials/items/${encodeURIComponent(itemId)}/unit-codes`;

export function unitCodeQuery(filters: Record<string, string | number | undefined>) {
  const query = new URLSearchParams();
  for (const [key, value] of Object.entries(filters))
    if (value !== undefined && String(value) !== '') query.set(key, String(value));
  const s = query.toString();
  return s ? `?${s}` : '';
}

/** Every unit code of a product matching the filters (pages of 500), oldest first. */
export async function allUnitCodes(
  itemId: string,
  filters: { status?: string; printed?: string } = {},
  max = MAX_LABELS,
): Promise<Row[]> {
  const out: Row[] = [];
  let after = '';
  do {
    const page = await request<UnitCodePage>(
      unitCodesPath(itemId) + unitCodeQuery({ ...filters, limit: 500, after }),
    );
    out.push(...page.items);
    after = page.next;
  } while (after && out.length < max);
  return out.slice(0, max);
}

/** One summary line: "12 in stock · 3 sold · 2 not printed". */
export function summaryLine(summary: UnitCodeSummary | undefined): string {
  if (!summary) return '';
  const s = summary.statuses ?? {};
  const parts = [`${Number(s.IN_STOCK ?? 0)} in stock`];
  if (Number(s.SOLD ?? 0)) parts.push(`${Number(s.SOLD)} sold`);
  if (Number(s.RETURNED ?? 0)) parts.push(`${Number(s.RETURNED)} returned (to check)`);
  if (Number(s.RESERVED ?? 0)) parts.push(`${Number(s.RESERVED)} on a transfer`);
  if (Number(s.DEFECTIVE ?? 0)) parts.push(`${Number(s.DEFECTIVE)} defective`);
  parts.push(`${Number(summary.not_printed ?? 0)} not printed`);
  return parts.join(' · ');
}

/** The label of the "generate" button: all the stock without a code, capped at one command's 500. */
export function generateAllLabel(withoutCode: number): string {
  if (withoutCode <= 0) return 'Every unit in stock has a code';
  if (withoutCode > MAX_CODES) return `Generate codes for ${MAX_CODES} of ${withoutCode}`;
  return `Generate codes for all ${withoutCode} in stock`;
}

// ------------------------------------------------------------------ scan session

export type ScanState = 'checking' | 'ready' | 'refused';
export type ScanEntry = { code: string; state: ScanState; reason: string };

/**
 * A scanned code added to the session list: normalised, refused at once when it is blank, malformed or already in the
 * list ("checking" otherwise, until the server says whether it is free).
 */
export function addScan(
  list: ScanEntry[],
  raw: string,
  format: SerialFormat = 'ANY',
): { list: ScanEntry[]; entry: ScanEntry | null } {
  const code = format === 'IMEI' ? normalizeSerial(raw).replace(/\s+/g, '') : normalizeSerial(raw);
  if (!code) return { list, entry: null };
  if (list.some((e) => e.code === code)) {
    const entry: ScanEntry = { code, state: 'refused', reason: 'Already scanned in this session.' };
    return { list, entry };
  }
  const problem = formatProblem(code, format);
  const entry: ScanEntry = problem
    ? { code, state: 'refused', reason: problem }
    : { code, state: 'checking', reason: '' };
  return { list: [entry, ...list], entry };
}

/** The server's answer for one code (`GET …/unit-codes/check`). */
export function settleScan(list: ScanEntry[], code: string, free: boolean, reason: string): ScanEntry[] {
  return list.map((e) =>
    e.code === code && e.state === 'checking'
      ? { code, state: free ? 'ready' : 'refused', reason: free ? '' : reason || 'Cannot be used.' }
      : e,
  );
}

export const removeScan = (list: ScanEntry[], code: string) => list.filter((e) => e.code !== code);

/** Ready codes in scan order (oldest first), what Save sends. */
export const readyCodes = (list: ScanEntry[]) =>
  list
    .filter((e) => e.state === 'ready')
    .map((e) => e.code)
    .reverse();

/** "12 scanned · 10 ready · 2 refused" and whether Save can run. */
export function scanTotals(list: ScanEntry[], room: number | null) {
  const ready = list.filter((e) => e.state === 'ready').length;
  const refused = list.filter((e) => e.state === 'refused').length;
  const checking = list.filter((e) => e.state === 'checking').length;
  let problem = '';
  if (checking) problem = 'Checking the last codes…';
  else if (!ready) problem = 'Scan at least one new code.';
  else if (room !== null && ready > room)
    problem = `Only ${room} unit${room === 1 ? '' : 's'} in stock without a code here: remove ${ready - room} code${ready - room === 1 ? '' : 's'} or receive the stock first.`;
  else if (ready > MAX_CODES) problem = `Save at most ${MAX_CODES} codes at a time.`;
  const line = `${list.length} scanned · ${ready} ready${refused ? ` · ${refused} refused` : ''}`;
  return { ready, refused, checking, line, problem };
}

// ------------------------------------------------------------------ labels

export type UnitLabelProduct = { id: string; sku: string; name: string; uom?: string };
export type UnitLabelGroup = { item: UnitLabelProduct; units: { id: string; code: string }[] };

/** One label per unit: its own code, the product's name, SKU and price. */
export function unitLabelJobs(groups: UnitLabelGroup[], prices: Record<string, string>): LabelJob[] {
  return groups.flatMap((g) =>
    g.units.map((u) => ({
      barcode: u.code,
      name: g.item.name,
      sku: g.item.sku,
      unit: g.item.uom,
      price: prices[g.item.id] ?? null,
      copies: 1,
    })),
  );
}

export const labelCount = (groups: UnitLabelGroup[]) => groups.reduce((n, g) => n + g.units.length, 0);

/** Records the printed labels (`POST /serials/unit-codes/printed`, in chunks of the server's 2000). */
export async function markPrinted(unitIds: string[]): Promise<number> {
  let done = 0;
  for (let i = 0; i < unitIds.length; i += MAX_LABELS) {
    const chunk = unitIds.slice(i, i + MAX_LABELS);
    await request('/serials/unit-codes/printed', { unitIds: chunk });
    done += chunk.length;
  }
  return done;
}

/** A unit row as a label unit. */
export const labelUnit = (row: Row) => ({ id: text(row.id), code: text(row.code) });

/** The units of each product for a label run: those never printed, or every unit in stock. */
export async function loadLabelGroups(
  items: UnitLabelProduct[],
  scope: 'not_printed' | 'in_stock',
): Promise<UnitLabelGroup[]> {
  const groups: UnitLabelGroup[] = [];
  let left = MAX_LABELS;
  for (const item of items) {
    if (left <= 0) break;
    const rows = await allUnitCodes(
      item.id,
      scope === 'not_printed' ? { status: 'IN_STOCK', printed: 'no' } : { status: 'IN_STOCK' },
      left,
    );
    left -= rows.length;
    groups.push({ item, units: rows.map(labelUnit) });
  }
  return groups;
}
