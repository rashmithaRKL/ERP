import type { DocumentSnapshot, SnapshotLine } from './snapshot';

// Test data only: imported by *.test.ts(x) files, never by the app.
/** A V100 snapshot as `docs/api/API.md` (MB-27b) describes it; override what a test needs. */
export function snapshotOf(overrides: Partial<DocumentSnapshot> = {}): DocumentSnapshot {
  return {
    document_type: 'CUSTOMER_INVOICE',
    document_id: 'inv-1',
    document_number: 'INV-000123',
    snapshot_source: 'POSTED',
    captured_at: '2026-12-18T03:45:02.120Z',
    party_id: 'cust-1',
    party_type: 'CUSTOMER',
    party_name: 'Ceylon Foods Ltd',
    party_email: 'accounts@example.lk',
    party_phone: '+94 11 234 5678',
    billing_address: '12 Galle Road, Colombo 03',
    tax_id: '114567890-7000',
    tax_registered: true,
    tax_exemption_reference: null,
    seller_name: 'DexLanka Foods',
    seller_tax_regime: 'LK',
    currency: 'LKR',
    prices_include_tax: false,
    register_code: null,
    register_name: null,
    receipt_header: null,
    receipt_footer: null,
    party_changed: false,
    lines: [],
    ...overrides,
  };
}

/** An empty snapshot line; tests spread the fields they need over it. */
export const snapshotLine: SnapshotLine = {
  line_no: 1,
  line_id: null,
  kind: 'DELIVERY',
  item_id: null,
  sku: null,
  item_name: null,
  description: null,
  quantity: null,
  unit: null,
  unit_price: null,
  discount_pct: null,
  discount_amount: null,
  net_amount: null,
  tax_code_id: null,
  tax_code: null,
  tax_code_name: null,
  tax_kind: null,
  tax_rate: null,
  tax_amount: null,
  gross_amount: null,
};
