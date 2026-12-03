import { useState } from 'react';
import { useQuery } from '@tanstack/react-query';
import { ArrowDownToLine, Printer } from 'lucide-react';
import { useUrlParams } from '../../app/urlState';
import { useWorkspace } from '../../app/workspace';
import { Panel, Table } from '../../components';
import type { Column } from '../../components';
import { request } from '../../lib/api';
import type { Row, Value } from '../../lib/api';
import { money, text, today } from '../../lib/format';
import { download, params } from '../admin/api';
import { QueryState } from '../admin/shared';
import { escapeHtml, printHtml } from '../receivables/statement';
import { pct, previousMonth, TAX } from './api';

type Field = [key: string, label: string, format?: (value: Value) => string];
const vat: Field[] = [
  ['posting_date', 'Posted'],
  ['document_date', 'Document date'],
  ['source_number', 'Document'],
  ['partner', 'Partner'],
  ['partner_tax_id', 'Tax ID'],
  ['codes', 'Codes'],
  ['standard_base', 'Standard-rated value', money],
  ['zero_rated_base', 'Zero-rated value', money],
  ['exempt_base', 'Exempt value', money],
  ['vat', 'VAT', money],
  ['levy', 'Levy', money],
  ['total', 'Total', money],
];
const schedules = [
  { path: 'vat-output', name: 'VAT output listing', columns: vat },
  { path: 'vat-input', name: 'VAT input listing', columns: vat },
  {
    path: 'wht',
    name: 'WHT schedule',
    columns: [
      ['month', 'Month'],
      ['posting_date', 'Posted'],
      ['supplier', 'Supplier'],
      ['supplier_tax_id', 'Tax ID'],
      ['payment_number', 'Payment'],
      ['certificate', 'Certificate'],
      ['entry', 'Entry'],
      ['rate', 'Rate', pct],
      ['base', 'Base', money],
      ['tax', 'Withheld', money],
    ] satisfies Field[],
  },
  {
    path: 'levies',
    name: 'Levy summary',
    columns: [
      ['levy_code', 'Levy code'],
      ['month', 'Month'],
      ['tax_code', 'Tax code'],
      ['rate', 'Effective rate', pct],
      ['base', 'Base', money],
      ['levy', 'Levy', money],
      ['documents', 'Documents'],
    ] satisfies Field[],
  },
];
type Schedule = {
  title: string;
  label: string;
  disclaimer: string;
  currency: string;
  rows: Row[];
  totals: Record<string, Value>;
  ledger?: Record<string, Value>;
  truncated: boolean;
};

export function printTaxDocument(
  title: string,
  metadata: string[],
  fields: Field[],
  rows: Record<string, Value>[],
) {
  const note = metadata.map((value) => `<p>${escapeHtml(value)}</p>`).join('');
  const heading = fields.map(([, label]) => `<th scope="col">${escapeHtml(label)}</th>`).join('');
  const body = rows
    .map(
      (row) =>
        `<tr>${fields.map(([key, , format = text]) => `<td>${escapeHtml(format(row[key]))}</td>`).join('')}</tr>`,
    )
    .join('');
  printHtml(
    `<!doctype html><html lang="en"><head><meta charset="utf-8"><title>${escapeHtml(title)}</title>
    <style>body{font:11px system-ui,sans-serif;color:#172131}p{margin:6px 0}table{width:100%;border-collapse:collapse;margin-top:16px}th,td{padding:5px;text-align:left;border-bottom:1px solid #ccc}tr{break-inside:avoid}</style>
    </head><body><h1>${escapeHtml(title)}</h1>${note}<table><thead><tr>${heading}</tr></thead><tbody>${body}</tbody></table></body></html>`,
  );
}

export function StatutorySchedules() {
  const [url, update] = useUrlParams();
  const { notify, refresh } = useWorkspace();
  const [exporting, setExporting] = useState(false);
  const selected = schedules.find((schedule) => schedule.path === url.get('taxSchedule')) ?? schedules[0];
  const prior = previousMonth(today());
  const from = url.get('taxFrom') ?? prior.from;
  const to = url.get('taxTo') ?? prior.to;
  const path = `/tax/schedules/${selected.path}`;
  const valid = !!from && !!to && from <= to;
  const query = useQuery({
    queryKey: [TAX, 'schedule', selected.path, from, to],
    queryFn: () => request<Schedule>(`${path}${params({ from, to })}`),
    enabled: valid,
  });
  const data = query.data;

  async function exportCsv() {
    setExporting(true);
    try {
      await download(`${path}/export${params({ from, to })}`, `${selected.path}-${from}-to-${to}.csv`);
      notify('Statutory schedule downloaded.');
      await refresh();
    } catch (error) {
      notify((error as Error).message);
    } finally {
      setExporting(false);
    }
  }

  const columns: Column[] = selected.columns.map(([key, label, format = text]) => ({
    label,
    render: (row) => format(row[key]) || '—',
  }));
  const rows = data?.rows.map((row, index) => ({ ...row, id: String(index) })) ?? [];
  const totals = selected.columns
    .filter(([key]) => data?.totals[key] != null)
    .map(([key, label, format = text]) => ({ key, label, value: format(data!.totals[key]) }));
  const totalText = totals.map(({ label, value }) => `${label} ${value}`).join(' · ');
  return (
    <Panel
      title={selected.name}
      subtitle="Prepared for review, not an official filing format"
      action={
        <div className="adm-actions">
          <button
            type="button"
            className="button secondary small"
            onClick={exportCsv}
            disabled={!data || exporting}
          >
            <ArrowDownToLine size={14} /> {exporting ? 'Exporting…' : 'Export CSV'}
          </button>
          <button
            type="button"
            className="button secondary small"
            disabled={!data}
            onClick={() =>
              data &&
              printTaxDocument(
                data.title,
                [
                  data.label,
                  `${from} to ${to} · ${data.currency}`,
                  totalText,
                  ...(data.truncated ? ['Only the rows available on screen are printed.'] : []),
                ],
                selected.columns,
                rows,
              )
            }
          >
            <Printer size={14} /> Print
          </button>
        </div>
      }
    >
      <div className="adm-toolbar">
        <div className="adm-filters">
          <label className="adm-date">
            Schedule
            <select value={selected.path} onChange={(e) => update({ taxSchedule: e.target.value })}>
              {schedules.map((schedule) => (
                <option key={schedule.path} value={schedule.path}>
                  {schedule.name}
                </option>
              ))}
            </select>
          </label>
          <label className="adm-date">
            From
            <input type="date" value={from} max={to} onChange={(e) => update({ taxFrom: e.target.value })} />
          </label>
          <label className="adm-date">
            To
            <input type="date" value={to} min={from} onChange={(e) => update({ taxTo: e.target.value })} />
          </label>
        </div>
      </div>
      {!valid ? (
        <p className="adm-note" role="status">
          Choose a valid date range.
        </p>
      ) : (
        <QueryState pending={query.isPending} error={query.error} retry={() => query.refetch()}>
          {data && (
            <>
              <p className="adm-note">{data.disclaimer}</p>
              {rows.length ? (
                <>
                  <div className="adm-actions">
                    {totals.map(({ key, label, value }) => (
                      <span className="adm-chip" key={key}>
                        {label} <strong>{value}</strong>
                      </span>
                    ))}
                  </div>
                  {data.ledger && (
                    <p className="adm-note">
                      Difference from ledger movement <strong>{money(data.ledger.difference)}</strong>
                    </p>
                  )}
                  <Table compact rows={rows} columns={columns} pageSize={25} label={selected.name} />
                  {data.truncated && (
                    <p className="adm-note">
                      The on-screen listing is limited to 1,000 rows. The totals include the full period.
                    </p>
                  )}
                </>
              ) : (
                <p className="adm-note">No transactions in this period.</p>
              )}
            </>
          )}
        </QueryState>
      )}
    </Panel>
  );
}
