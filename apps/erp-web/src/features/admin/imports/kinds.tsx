import type { Column } from '../../../components';
import type { Row, Value } from '../../../lib/api';
import { fmt, money, text } from '../../../lib/format';
import { Tone } from '../shared';

export type Kind = 'products' | 'items' | 'partners' | 'opening-stock';

export type KindMeta = {
  value: Kind;
  label: string;
  description: string;
  required: string[];
  optional: string[];
  /** Background kinds run as a chunked import job (V105); the others validate and commit in one request (V8). */
  background: boolean;
  /** Largest accepted upload in characters (an XLSX travels as base64, about 4/3 of its size). */
  maxChars: number;
  maxRows: number;
};

/**
 * Column names mirror the API (`ImportKind.required()/optional()`). The mapping step matches spreadsheet headers to
 * them ignoring case, spaces and punctuation, plus the synonyms in `ImportMapping.SYNONYMS`; to support a new column,
 * add it to the server kind and to the list here.
 */
export const KINDS: KindMeta[] = [
  {
    value: 'products',
    label: 'Products',
    description:
      'Creates products in the background, with optional retail details, barcodes, prices and opening lots for stocked items. Follow, cancel or retry imports of up to 20,000 rows.',
    required: ['sku', 'name'],
    optional: [
      'type',
      'uom',
      'category',
      'description',
      'barcode',
      'standard_cost',
      'selling_price',
      'tax_code',
      'reorder_level',
      'reorder_quantity',
      'lead_time_days',
      'variant_family',
      'variant_values',
      'opening_quantity',
      'unit_cost',
      'warehouse_code',
      'lot_number',
      'expiry_date',
      'quality_status',
      'brand',
      'primary_supplier_id',
      'supplier_sku',
      'storage_condition',
      'reorder_point',
      'sold_at_pos',
      'purchasable',
    ],
    background: true,
    maxChars: 8_000_000,
    maxRows: 20_000,
  },
  {
    value: 'items',
    label: 'Items',
    description:
      'Creates item master records through the same rules as New item (unique SKU, active unit, category by name). Types: RAW_MATERIAL, PACKAGING, SEMI_FINISHED, FINISHED_GOOD, SPARE_PART.',
    required: ['sku', 'name', 'type', 'uom', 'standard_cost'],
    optional: ['reorder_level', 'reorder_quantity', 'lead_time_days', 'category', 'description'],
    background: false,
    maxChars: 2_000_000,
    maxRows: 2_000,
  },
  {
    value: 'partners',
    label: 'Customers & suppliers',
    description:
      'Creates customers and suppliers (type CUSTOMER or SUPPLIER). A name that already exists for the same type is rejected, never duplicated.',
    required: ['type', 'name'],
    optional: [
      'email',
      'phone',
      'payment_days',
      'credit_limit',
      'tax_id',
      'billing_address',
      'shipping_address',
    ],
    background: false,
    maxChars: 2_000_000,
    maxRows: 2_000,
  },
  {
    value: 'opening-stock',
    label: 'Opening stock',
    description:
      'Posts opening lots in the item’s base unit at the given unit cost: one stock receipt per row and one balanced journal per inventory account against Opening equity. quality_status is RELEASED (default) or QUARANTINE; quarantined lots wait for a quality decision. expiry_date (yyyy-MM-dd) is optional.',
    required: ['item_sku', 'warehouse_code', 'quantity', 'unit_cost'],
    optional: ['lot_number', 'quality_status', 'expiry_date'],
    background: false,
    maxChars: 2_000_000,
    maxRows: 2_000,
  },
];

export const LABELS: Record<string, string> = {
  PRODUCTS: 'Products',
  ITEMS: 'Items',
  PARTNERS: 'Customers & suppliers',
  OPENING_STOCK: 'Opening stock',
};

export type Problem = { row: number | null; column: string | null; message: string };

/** `POST /admin/imports/{kind}/validate` and `POST /admin/import-jobs/{kind}/validate`. */
export type Preview = {
  kind: string;
  fileName: string;
  contentHash: string | null;
  rows: number;
  validRows: number;
  errorRows?: number;
  valid: boolean;
  errors: Problem[];
  errorCount?: number;
  warnings: Problem[];
  warningCount?: number;
  preview: Row[];
  summary: Record<string, Value | Record<string, Value>>;
  alreadyImported: Row | null;
};

/** `POST /admin/imports/{kind}/inspect`. */
export type Inspection = {
  kind: string;
  fileName: string;
  format: string;
  sheets: string[];
  sheet: string | null;
  rows: number;
  headers: { source: string; key: string; suggested: string; samples: string[] }[];
  columns: { required: string[]; optional: string[]; code: string[] };
  background: boolean;
};

export const JOB_STATUS: Record<
  string,
  { label: string; tone: 'green' | 'amber' | 'red' | 'blue' | 'gray' }
> = {
  QUEUED: { label: 'Queued', tone: 'blue' },
  RUNNING: { label: 'Importing', tone: 'blue' },
  COMPLETED: { label: 'Completed', tone: 'green' },
  COMPLETED_WITH_ERRORS: { label: 'Completed with errors', tone: 'amber' },
  CANCELLED: { label: 'Cancelled', tone: 'gray' },
};

export function jobActive(job: Row | undefined) {
  return !!job && (job.status === 'QUEUED' || job.status === 'RUNNING');
}

const status = (r: Row) =>
  r.quality_status === 'QUARANTINE' ? (
    <Tone tone="amber">Quarantine</Tone>
  ) : (
    <Tone tone="green">Released</Tone>
  );

export const PREVIEW_COLUMNS: Record<Kind, Column[]> = {
  products: [
    { label: 'Row', key: 'row' },
    {
      label: 'Product',
      render: (r) => (
        <div className="cell-stack">
          <strong>{text(r.sku)}</strong>
          <span>{text(r.name)}</span>
        </div>
      ),
    },
    { label: 'Category', render: (r) => text(r.category) || '—' },
    { label: 'Variant', render: (r) => text(r.variant) || '—' },
    { label: 'Barcode', render: (r) => text(r.barcode) || '—' },
    { label: 'Unit', key: 'uom' },
    { label: 'Price', render: (r) => (r.selling_price === null ? '—' : money(r.selling_price)) },
    {
      label: 'Opening stock',
      render: (r) =>
        r.opening_quantity === null
          ? '—'
          : `${fmt(r.opening_quantity, 6)} ${text(r.uom)} in ${text(r.warehouse_code)} at ${money(r.unit_cost)}`,
    },
  ],
  items: [
    { label: 'Row', key: 'row' },
    { label: 'SKU', key: 'sku' },
    { label: 'Name', key: 'name' },
    {
      label: 'Type',
      render: (r) => <span className="capitalize">{text(r.type).toLowerCase().replaceAll('_', ' ')}</span>,
    },
    { label: 'Unit', key: 'uom' },
    { label: 'Standard cost', render: (r) => money(r.standard_cost) },
    { label: 'Category', render: (r) => text(r.category) || '—' },
  ],
  partners: [
    { label: 'Row', key: 'row' },
    { label: 'Type', render: (r) => <span className="capitalize">{text(r.type).toLowerCase()}</span> },
    { label: 'Name', key: 'name' },
    { label: 'Email', render: (r) => text(r.email) || '—' },
    { label: 'Terms', render: (r) => `${text(r.payment_days)} days` },
    { label: 'Credit limit', render: (r) => (r.credit_limit === null ? '—' : money(r.credit_limit)) },
  ],
  'opening-stock': [
    { label: 'Row', key: 'row' },
    {
      label: 'Item',
      render: (r) => (
        <div className="cell-stack">
          <strong>{text(r.item_sku)}</strong>
          <span>{text(r.item)}</span>
        </div>
      ),
    },
    { label: 'Warehouse', render: (r) => `${text(r.warehouse_code)} · ${text(r.warehouse)}` },
    {
      label: 'Lot',
      render: (r) =>
        r.lot_generated ? <span className="muted">Generated on import</span> : text(r.lot_number),
    },
    { label: 'Expiry', render: (r) => text(r.expiry_date) || '—' },
    { label: 'Quantity', render: (r) => `${fmt(r.quantity, 6)} ${text(r.uom)}` },
    { label: 'Unit cost', render: (r) => money(r.unit_cost) },
    { label: 'Value', render: (r) => money(r.value) },
    { label: 'Status', render: status },
  ],
};
