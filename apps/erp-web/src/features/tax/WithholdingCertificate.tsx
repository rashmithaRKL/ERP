import { useState } from 'react';
import { useQuery } from '@tanstack/react-query';
import { ArrowDownToLine, Printer } from 'lucide-react';
import { useWorkspace } from '../../app/workspace';
import { Overlay, Table } from '../../components';
import { request } from '../../lib/api';
import type { Row } from '../../lib/api';
import { money, text } from '../../lib/format';
import { download } from '../admin/api';
import { QueryState, Tone } from '../admin/shared';
import { pct, TAX } from './api';
import { printTaxDocument } from './StatutorySchedules';

const amounts = [
  ['allocated', 'Allocated'],
  ['base', 'Withholding base'],
  ['tax', 'Tax withheld'],
] as const;
const fields = [
  ['invoice_number', 'Invoice'],
  ['supplier_reference', 'Supplier reference'],
  ['invoice_date', 'Invoice date'],
] as const;

type Certificate = {
  number: string;
  agent: string;
  supplier_name: string;
  supplier_tax_id: string | null;
  payment_number: string;
  payment_date: string;
  tax_code: string;
  rate: number;
  base: number;
  tax: number;
  net_paid: number;
  currency: string;
  status: string;
  cancellation_date: string | null;
  cancel_reason: string | null;
  label: string;
  disclaimer: string;
  lines: Row[];
};

export function WithholdingCertificate({ id, onClose }: { id: string; onClose: () => void }) {
  const { notify } = useWorkspace();
  const [exporting, setExporting] = useState(false);
  const path = `/tax/withholding/certificates/${encodeURIComponent(id)}`;
  const query = useQuery({
    queryKey: [TAX, 'certificate', id],
    queryFn: () => request<Certificate>(path),
  });
  const c = query.data;
  const rows = c?.lines.map((line, index) => ({ ...line, id: String(index) })) ?? [];

  async function exportCsv() {
    if (!c) return;
    setExporting(true);
    try {
      await download(`${path}/export`, `${c.number}.csv`);
      notify('Withholding certificate downloaded.');
    } catch (error) {
      notify((error as Error).message);
    } finally {
      setExporting(false);
    }
  }

  const facts = c
    ? [
        ['Withholding agent', c.agent],
        ['Supplier', c.supplier_name],
        ['Supplier tax ID', c.supplier_tax_id || '—'],
        ['Payment', `${c.payment_number} · ${c.payment_date}`],
        ['Withholding code', `${c.tax_code} · ${pct(c.rate)}`],
        ['Withholding base', money(c.base)],
        ['Tax withheld', money(c.tax)],
        ['Net paid', money(c.net_paid)],
        ...(c.cancellation_date ? [['Cancelled', `${c.cancellation_date} · ${c.cancel_reason ?? ''}`]] : []),
      ]
    : [];
  return (
    <Overlay title={c?.number ?? 'Withholding certificate'} subtitle={c?.label} onClose={onClose} drawer wide>
      <QueryState pending={query.isPending} error={query.error} retry={() => query.refetch()}>
        {c && (
          <>
            <div className="drawer-body">
              <Tone tone={c.status === 'ISSUED' ? 'green' : 'gray'}>
                {c.status === 'ISSUED' ? 'Issued' : 'Cancelled'}
              </Tone>
              <p className="adm-note">{c.disclaimer}</p>
              <dl className="tax-certificate-facts">
                {facts.map(([label, value]) => (
                  <div key={label}>
                    <dt>{label}</dt>
                    <dd>{value}</dd>
                  </div>
                ))}
              </dl>
              <Table
                compact
                label="Withholding by allocated invoice"
                rows={rows}
                columns={[
                  ...fields.map(([key, label]) => ({ key, label })),
                  ...amounts.map(([key, label]) => ({ label, render: (row: Row) => money(row[key]) })),
                ]}
              />
            </div>
            <div className="dialog-footer">
              <button type="button" className="button secondary" onClick={exportCsv} disabled={exporting}>
                <ArrowDownToLine size={14} /> {exporting ? 'Exporting…' : 'Export CSV'}
              </button>
              <button
                type="button"
                className="button secondary"
                onClick={() =>
                  printTaxDocument(
                    c.number,
                    [
                      c.label,
                      c.disclaimer,
                      c.currency,
                      ...facts.map(([label, value]) => `${label} · ${value}`),
                    ],
                    [
                      ...fields.map(([key, label]): [string, string] => [key, label]),
                      ...amounts.map(([key, label]): [string, string, typeof money] => [key, label, money]),
                    ],
                    rows,
                  )
                }
              >
                <Printer size={14} /> Print
              </button>
            </div>
          </>
        )}
      </QueryState>
    </Overlay>
  );
}

export type PaymentWithholding = {
  status?: string;
  mode: 'ESTIMATE' | 'PREVIEW' | 'CERTIFICATE' | 'NONE';
  applies: boolean;
  tax: number;
  net: number;
  message?: string;
  certificate?: { id: string; number: string };
};

export function WithholdingAmounts({ value }: { value: PaymentWithholding }) {
  return (
    <>
      <span>
        Tax withheld <strong>{money(value.tax)}</strong>
      </span>
      <span>
        Net to pay <strong>{money(value.net)}</strong>
      </span>
      {value.message && <span>{text(value.message)}</span>}
    </>
  );
}
