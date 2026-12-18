import type { Value } from '../../lib/api';
import { text } from '../../lib/format';

/**
 * V100 (MB-27b) document snapshots: the party, seller, register and line details stored when a commercial document
 * posted (`snapshot` on the invoice, credit note, receipt, supplier invoice, debit note and POS sale/return reads).
 * `null` only for a draft or cancelled-draft customer invoice, which keep showing live master data.
 */
export type SnapshotLine = {
  line_no: number;
  line_id: string | null;
  kind: string | null;
  item_id: string | null;
  sku: string | null;
  item_name: string | null;
  description: string | null;
  quantity: number | null;
  unit: string | null;
  unit_price: number | null;
  discount_pct: number | null;
  discount_amount: number | null;
  net_amount: number | null;
  tax_code_id: string | null;
  tax_code: string | null;
  tax_code_name: string | null;
  tax_kind: string | null;
  tax_rate: number | null;
  tax_amount: number | null;
  gross_amount: number | null;
};

export type DocumentSnapshot = {
  document_type: string;
  document_id: string;
  document_number: string;
  /** `POSTED`: captured when the document posted; `BACKFILL`: a document posted before V100, details as of then. */
  snapshot_source: 'POSTED' | 'BACKFILL';
  captured_at: string;
  // Till roles get a POS snapshot reduced to the printed fields, so contact and tax fields may be absent.
  party_id?: string | null;
  party_type?: 'CUSTOMER' | 'SUPPLIER' | null;
  party_name: string | null;
  party_email?: string | null;
  party_phone?: string | null;
  billing_address?: string | null;
  tax_id?: string | null;
  tax_registered?: boolean | null;
  tax_exemption_reference?: string | null;
  seller_name: string | null;
  seller_tax_regime?: string | null;
  currency?: string | null;
  prices_include_tax?: boolean | null;
  register_code: string | null;
  register_name: string | null;
  receipt_header: string | null;
  receipt_footer: string | null;
  /** Computed on read: the partner's current name, billing address or tax ID differs from the snapshot. */
  party_changed?: boolean;
  lines: SnapshotLine[];
};

/** The snapshot applies to the row: a snapshot of another document (a mismatched `document_id`) is ignored. */
function appliesTo(
  snapshot: DocumentSnapshot | null | undefined,
  documentId: unknown,
): snapshot is DocumentSnapshot {
  if (!snapshot) return false;
  const id = text(documentId);
  return !id || !snapshot.document_id || snapshot.document_id === id;
}

/** Where a document read keeps its party details; only the keys given are replaced. */
export type PartyKeys = { name?: string; address?: string; taxId?: string; email?: string };

/**
 * The document row with its party details as posted. The server already answers posted documents with the snapshot's
 * values; this keeps every view and print on the snapshot whatever the row carries. A walk-in POS snapshot has no
 * party name, so the row's own name stays.
 */
export function withSnapshotParty<T extends Record<string, Value>>(
  row: T,
  snapshot: DocumentSnapshot | null | undefined,
  keys: PartyKeys,
): T {
  if (!appliesTo(snapshot, row.id)) return row;
  const out: Record<string, Value> = { ...row };
  if (keys.name && snapshot.party_name) out[keys.name] = snapshot.party_name;
  if (keys.address && snapshot.billing_address !== undefined) out[keys.address] = snapshot.billing_address;
  if (keys.taxId && snapshot.tax_id !== undefined) out[keys.taxId] = snapshot.tax_id;
  if (keys.email && snapshot.party_email !== undefined) out[keys.email] = snapshot.party_email;
  return out as T;
}

/**
 * A POS sale or return row (`sale` / `return` of the receipt reads) with the seller, register, printed header and
 * footer and the named customer as on the receipt when it was recorded. Other snapshots leave the row unchanged. A
 * return without a named customer (no `party_id`) keeps the server's `customer_name: null`, so no customer line prints.
 */
export function withSnapshotRegister<T extends Record<string, Value>>(
  row: T,
  snapshot: DocumentSnapshot | null | undefined,
): T {
  if (
    !appliesTo(snapshot, row.id) ||
    (snapshot.document_type !== 'POS_SALE' && snapshot.document_type !== 'POS_RETURN')
  )
    return row;
  const out: Record<string, Value> = { ...row };
  if (snapshot.seller_name) out.company = snapshot.seller_name;
  if (snapshot.register_name) out.register_name = snapshot.register_name;
  if (snapshot.register_code) out.register_code = snapshot.register_code;
  if (snapshot.receipt_header !== undefined) out.header_text = snapshot.receipt_header;
  if (snapshot.receipt_footer !== undefined) out.footer_text = snapshot.receipt_footer;
  const named = snapshot.document_type === 'POS_SALE' || !!snapshot.party_id;
  if (snapshot.party_name && named) out.customer_name = snapshot.party_name;
  return out as T;
}

/**
 * Document lines with the tax code, its name, the rate and the SKU as posted, matched to the snapshot by line id.
 * Lines without a snapshot line (or a document without a snapshot, or a snapshot of another document than
 * `documentId`) are returned unchanged.
 */
export function withSnapshotLines<T extends Record<string, Value>>(
  lines: T[],
  snapshot: DocumentSnapshot | null | undefined,
  documentId: unknown,
): T[] {
  if (!appliesTo(snapshot, documentId) || !snapshot.lines?.length) return lines;
  const byId = new Map(snapshot.lines.filter((l) => l.line_id).map((l) => [l.line_id, l]));
  return lines.map((line) => {
    const posted = byId.get(text(line.id));
    if (!posted) return line;
    return {
      ...line,
      sku: posted.sku ?? line.sku ?? null,
      tax_code: posted.tax_code ?? null,
      tax_code_name: posted.tax_code_name ?? null,
      tax_rate: posted.tax_rate ?? null,
    };
  });
}

/** A snapshot time as a business date in Colombo: `18 Dec 2026`. */
export function snapshotDate(iso: unknown) {
  const d = new Date(text(iso));
  if (!text(iso) || Number.isNaN(d.getTime())) return '';
  return d.toLocaleDateString('en-GB', {
    timeZone: 'Asia/Colombo',
    day: 'numeric',
    month: 'short',
    year: 'numeric',
  });
}

/**
 * Plain notes for a posted document's view: a backfilled snapshot ("as of V100", not "as posted") and a partner whose
 * details changed since. `party` names the partner in the sentence ("Customer", "Supplier").
 */
export function snapshotNotes(snapshot: DocumentSnapshot | null | undefined, party: string): string[] {
  if (!snapshot) return [];
  const notes: string[] = [];
  const backfill = snapshot.snapshot_source === 'BACKFILL';
  if (backfill)
    notes.push(
      `Posted before document details were stored: names, addresses and tax codes are as of ${snapshotDate(snapshot.captured_at)}; amounts are as posted, tax rates where the tax register recorded them.`,
    );
  if (snapshot.party_changed && snapshot.party_type)
    notes.push(
      `${party} details have changed since ${backfill ? 'then' : 'this document was posted'}; this document shows them as ${backfill ? 'stored' : 'posted'}.`,
    );
  return notes;
}
