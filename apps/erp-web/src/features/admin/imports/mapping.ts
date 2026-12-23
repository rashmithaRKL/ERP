/** V105 import intake helpers: upload encoding, remembered column mappings and their merge with suggestions. */
import { getBrowserStorage, readScoped, writeScoped } from '../../../lib/browserStorage';
import type { StorageOwner } from '../../../lib/browserStorage';

export type Format = 'CSV' | 'PASTE' | 'XLSX';

/** What the API receives for inspect, validate, commit and start (`AdminCommands.ImportFile` / `ImportUpload`). */
export type Upload = {
  fileName: string;
  content: string;
  format: Format;
  sheet?: string;
  mapping?: Record<string, string>;
  acceptErrors?: boolean;
};

/** One header of the file as `POST /admin/imports/{kind}/inspect` returns it. */
export type SourceHeader = { source: string; key: string; suggested: string; samples: string[] };

/** Bytes → base64 in chunks (a workbook can be several MB). */
export function toBase64(bytes: Uint8Array): string {
  let binary = '';
  const step = 0x8000;
  for (let i = 0; i < bytes.length; i += step)
    binary += String.fromCharCode(...bytes.subarray(i, Math.min(i + step, bytes.length)));
  return btoa(binary);
}

export function isWorkbook(name: string, type = '') {
  return (
    /\.xlsx$/i.test(name) || type === 'application/vnd.openxmlformats-officedocument.spreadsheetml.sheet'
  );
}

export function isText(name: string, type = '') {
  return /\.(csv|txt|tsv)$/i.test(name) || type === 'text/csv' || type === 'text/plain';
}

/** Reads a chosen or dropped file as an upload (CSV text, or a workbook as base64). */
export async function readUpload(file: File): Promise<Upload> {
  if (isWorkbook(file.name, file.type))
    return {
      fileName: file.name,
      content: toBase64(new Uint8Array(await file.arrayBuffer())),
      format: 'XLSX',
    };
  return { fileName: file.name, content: await file.text(), format: 'CSV' };
}

/** Cells pasted from a spreadsheet: tab separated, header in the first line. */
export function pasted(text: string): Upload {
  return { fileName: 'Pasted cells', content: text, format: text.includes('\t') ? 'PASTE' : 'CSV' };
}

/**
 * The mapping this account used last time in this workspace for an import type (`source key → column`, '' =
 * ignored). MB-1f: scoped to the account and removed at sign-out like every scoped preference.
 */
export function remembered(
  kind: string,
  owner: StorageOwner,
  storage: Pick<Storage, 'getItem'> | undefined = getBrowserStorage(),
) {
  try {
    const raw = readScoped('importMapping', owner, storage, kind);
    const parsed = raw ? (JSON.parse(raw) as unknown) : {};
    if (!parsed || typeof parsed !== 'object' || Array.isArray(parsed)) return {};
    return Object.fromEntries(
      Object.entries(parsed as Record<string, unknown>).filter(([, v]) => typeof v === 'string'),
    ) as Record<string, string>;
  } catch {
    return {};
  }
}

export function remember(
  kind: string,
  owner: StorageOwner,
  mapping: Record<string, string>,
  headers: SourceHeader[],
  storage: Pick<Storage, 'getItem' | 'setItem'> | undefined = getBrowserStorage(),
) {
  const next = { ...remembered(kind, owner, storage) };
  for (const h of headers) next[h.key] = mapping[h.source] ?? '';
  // Private windows and blocked storage: the mapping is simply not remembered.
  writeScoped('importMapping', owner, JSON.stringify(next), storage, kind);
}

/**
 * The starting mapping (source header → column): what this browser chose before for the same header when that column
 * still exists, otherwise the server's suggestion. A column is used once; later duplicates are left unmapped.
 */
export function initialMapping(
  headers: SourceHeader[],
  columns: string[],
  previous: Record<string, string>,
): Record<string, string> {
  const used = new Set<string>();
  const out: Record<string, string> = {};
  for (const h of headers) {
    const prior = previous[h.key];
    const choice =
      prior !== undefined && (prior === '' || columns.includes(prior)) ? prior : h.suggested || '';
    out[h.source] = choice && !used.has(choice) ? choice : '';
    if (out[h.source]) used.add(out[h.source]);
  }
  return out;
}

/** Required columns no source column is mapped to. */
export function missingRequired(mapping: Record<string, string>, required: string[]) {
  const mapped = new Set(Object.values(mapping));
  return required.filter((c) => !mapped.has(c));
}

/** Columns chosen for more than one source column. */
export function duplicateTargets(mapping: Record<string, string>) {
  const seen = new Set<string>();
  const twice = new Set<string>();
  for (const v of Object.values(mapping)) {
    if (!v) continue;
    if (seen.has(v)) twice.add(v);
    seen.add(v);
  }
  return [...twice];
}

/** `opening_quantity` → `Opening quantity`. */
export function columnLabel(column: string) {
  const text = column.replaceAll('_', ' ');
  return text.charAt(0).toUpperCase() + text.slice(1);
}
