import { describe, expect, it } from 'vitest';
import type { Row } from '../../lib/api';
import type { DocumentSnapshot } from './snapshot';
import { snapshotLine, snapshotOf } from './snapshotFixture';
import {
  snapshotDate,
  snapshotNotes,
  withSnapshotLines,
  withSnapshotParty,
  withSnapshotRegister,
} from './snapshot';

const live = {
  id: 'inv-1',
  customer: 'Ceylon Foods (renamed)',
  billing_address: '99 New Street',
  customer_tax_id: 'NEW-TIN',
  customer_email: 'new@example.lk',
  status: 'POSTED',
};
const keys = {
  name: 'customer',
  address: 'billing_address',
  taxId: 'customer_tax_id',
  email: 'customer_email',
};

describe('V100 document snapshots', () => {
  it('replaces the party details of a posted document with the snapshot', () => {
    const row = withSnapshotParty(live, snapshotOf(), keys);
    expect(row).toMatchObject({
      customer: 'Ceylon Foods Ltd',
      billing_address: '12 Galle Road, Colombo 03',
      customer_tax_id: '114567890-7000',
      customer_email: 'accounts@example.lk',
      status: 'POSTED',
    });
    // A partner without an address or tax ID when posted prints none, not today's.
    expect(withSnapshotParty(live, snapshotOf({ billing_address: null, tax_id: null }), keys)).toMatchObject({
      billing_address: null,
      customer_tax_id: null,
    });
  });

  it('keeps live data for a draft (no snapshot) and keys it was not asked for', () => {
    expect(withSnapshotParty(live, null, keys)).toBe(live);
    expect(withSnapshotParty(live, undefined, keys)).toBe(live);
    expect(withSnapshotParty(live, snapshotOf(), { name: 'customer' }).billing_address).toBe('99 New Street');
  });

  it('takes tax codes and rates of lines from the snapshot by line id', () => {
    const lines: Row[] = [
      { id: 'l1', description: 'Biscuits', tax_code: 'VAT-NEW', sku: 'FG-NEW' },
      { id: 'l2', description: 'Freight', tax_code: 'VAT-NEW' },
    ];
    const snapshot = snapshotOf({
      lines: [
        {
          ...snapshotLine,
          line_id: 'l1',
          tax_code: 'VAT18',
          tax_code_name: 'VAT 18 %',
          tax_rate: 18,
          sku: 'FG-100',
        },
      ],
    });
    const [first, second] = withSnapshotLines(lines, snapshot, 'inv-1');
    expect(first).toMatchObject({
      tax_code: 'VAT18',
      tax_code_name: 'VAT 18 %',
      tax_rate: 18,
      sku: 'FG-100',
    });
    expect(second).toBe(lines[1]);
    expect(withSnapshotLines(lines, null, 'inv-1')).toBe(lines);
    // A snapshot of another document never changes these lines.
    expect(withSnapshotLines(lines, snapshot, 'inv-2')).toBe(lines);
  });

  it('uses the register, receipt texts and customer of a POS snapshot only', () => {
    const sale = {
      company: 'Renamed Co',
      register_name: 'Counter (renamed)',
      register_code: 'FRONT',
      header_text: 'New header',
      footer_text: 'New footer',
      customer_name: 'Walk-in',
    };
    const pos = snapshotOf({
      document_type: 'POS_SALE',
      seller_name: 'DexLanka Foods',
      register_code: 'FRONT',
      register_name: 'Front counter',
      receipt_header: 'Colombo 03',
      receipt_footer: null,
      party_type: null,
      party_name: null,
    });
    expect(withSnapshotRegister(sale, pos)).toEqual({
      company: 'DexLanka Foods',
      register_name: 'Front counter',
      register_code: 'FRONT',
      header_text: 'Colombo 03',
      footer_text: null,
      customer_name: 'Walk-in',
    });
    expect(withSnapshotRegister(sale, snapshotOf())).toBe(sale);
  });

  it('ignores a snapshot of another document', () => {
    const other = snapshotOf({ document_id: 'inv-2' });
    expect(withSnapshotParty(live, other, keys)).toBe(live);
    const sale = { id: 'sale-1', company: 'Renamed Co', customer_name: 'Renamed customer' };
    expect(withSnapshotRegister(sale, { ...other, document_type: 'POS_SALE' })).toBe(sale);
    expect(
      withSnapshotRegister(sale, { ...other, document_type: 'POS_SALE', document_id: 'sale-1' }),
    ).toMatchObject({
      company: 'DexLanka Foods',
      customer_name: 'Ceylon Foods Ltd',
    });
  });

  it('keeps a walk-in return without a customer and tolerates a till snapshot without contact or tax fields', () => {
    // The till's reduced snapshot: printed fields only.
    const till = {
      ...snapshotOf({
        document_type: 'POS_RETURN',
        document_id: 'ret-1',
        party_name: 'Walk-in customer',
        register_code: 'FRONT',
        register_name: 'Front counter',
        receipt_header: 'Colombo 03',
      }),
    } as Partial<DocumentSnapshot>;
    for (const key of [
      'party_id',
      'party_type',
      'party_email',
      'party_phone',
      'billing_address',
      'tax_id',
    ] as const)
      delete till[key];
    const walkIn = { id: 'ret-1', customer_name: null, company: 'Dex', header_text: null };
    expect(withSnapshotRegister(walkIn, till as DocumentSnapshot)).toEqual({
      id: 'ret-1',
      customer_name: null,
      company: 'DexLanka Foods',
      register_name: 'Front counter',
      register_code: 'FRONT',
      header_text: 'Colombo 03',
      footer_text: null,
    });
    const named = snapshotOf({ document_type: 'POS_RETURN', document_id: 'ret-1', party_id: 'cust-1' });
    expect(withSnapshotRegister(walkIn, named).customer_name).toBe('Ceylon Foods Ltd');
    expect(withSnapshotParty({ id: 'ret-1', customer: 'X' }, till as DocumentSnapshot, keys)).toEqual({
      id: 'ret-1',
      customer: 'Walk-in customer',
    });
  });

  it('notes a backfilled snapshot and a partner changed since posting', () => {
    expect(snapshotNotes(snapshotOf(), 'Customer')).toEqual([]);
    expect(snapshotNotes(null, 'Customer')).toEqual([]);
    expect(snapshotNotes(snapshotOf({ party_changed: true }), 'Supplier')).toEqual([
      'Supplier details have changed since this document was posted; this document shows them as posted.',
    ]);
    const backfilled = snapshotNotes(
      snapshotOf({ snapshot_source: 'BACKFILL', captured_at: '2026-12-17T20:00:00Z', party_changed: true }),
      'Customer',
    );
    // 20:00 UTC is already the next day in Colombo.
    expect(backfilled[0]).toContain('as of 18 Dec 2026');
    expect(backfilled[0]).toContain('amounts are as posted, tax rates where the tax register recorded them');
    expect(backfilled[1]).toBe(
      'Customer details have changed since then; this document shows them as stored.',
    );
    // A walk-in POS receipt has no partner to have changed.
    expect(snapshotNotes(snapshotOf({ party_type: null, party_changed: true }), 'Customer')).toEqual([]);
    expect(snapshotDate('')).toBe('');
  });
});
