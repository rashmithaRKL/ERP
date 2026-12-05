import { useState } from 'react';
import { useQuery } from '@tanstack/react-query';
import { Copy, Download, History, Mail, Printer } from 'lucide-react';
import { useWorkspace } from '../../app/workspace';
import { Empty, Overlay, Table } from '../../components';
import { request } from '../../lib/api';
import type { Row } from '../../lib/api';
import { date, fmt, money, num, text } from '../../lib/format';
import { dateTime, download } from '../admin/api';
import { QueryState } from '../inventory/shared';
import { printHtml } from '../receivables/statement';
import { Amount, Stats } from '../receivables/shared';
import { DUNNING, levelLabel } from './api';
import type { Letter, RunLetters } from './api';
import { letterText, lettersHtml, mailtoHref } from './letters';

/**
 * One issued dunning run (`GET /dunning/runs/{id}/letters`): its totals, one letter per customer and the selected
 * letter as recorded. Letters print one per page (all, or one), the run downloads as CSV, and each letter opens as an
 * email draft in the user's mail program or copies as text; the application sends nothing.
 */
export function RunDrawer({
  id,
  onClose,
  onHistory,
}: {
  id: string;
  onClose: () => void;
  onHistory: (customerId: string) => void;
}) {
  const { notify } = useWorkspace();
  const [selected, setSelected] = useState('');
  const [downloading, setDownloading] = useState(false);
  const query = useQuery({
    queryKey: [...DUNNING, 'run', id],
    queryFn: () => request<RunLetters>(`/dunning/runs/${encodeURIComponent(id)}/letters`),
  });
  const data = query.data;
  const run = data?.run;
  const letters = data?.letters ?? [];
  const current = letters.find((l) => l.id === selected) ?? letters[0];
  const rows: Row[] = letters.map((l) => ({
    id: l.id,
    customer: l.customer,
    email: l.email,
    level_no: l.level_no,
    level_name: l.level_name,
    invoice_count: l.invoice_count,
    total_amount: l.total_amount,
    hold_placed: l.hold_placed,
  }));

  const print = (chosen: Letter[]) =>
    data && printHtml(lettersHtml(chosen, data.company, `${text(run?.number)} dunning letters`));

  async function copy(letter: Letter) {
    try {
      await navigator.clipboard.writeText(letterText(letter));
      notify('Letter text copied successfully.');
    } catch {
      notify('Copying is not available here; select the letter text and copy it instead.');
    }
  }

  async function exportCsv() {
    setDownloading(true);
    try {
      await download(
        `/dunning/runs/${encodeURIComponent(id)}/export`,
        `dunning-run-${text(run?.number)}.csv`,
      );
      notify('Dunning run downloaded.');
    } catch (e) {
      notify((e as Error).message);
    } finally {
      setDownloading(false);
    }
  }

  return (
    <Overlay
      title={run ? `Dunning run ${text(run.number)}` : 'Dunning run'}
      subtitle="Letters as issued; the texts and amounts are a record and do not change"
      onClose={onClose}
      drawer
      wide
    >
      <div className="drawer-body">
        <QueryState pending={query.isPending} error={query.error} retry={() => query.refetch()}>
          {run && (
            <>
              <Stats
                items={[
                  ['As of', date(run.as_of)],
                  ['Letters', fmt(run.letter_count)],
                  ['Overdue total', money(run.total_amount)],
                  [
                    'Credit holds placed',
                    fmt(run.holds_placed),
                    num(run.holds_placed) ? 'rcv-overdue' : undefined,
                  ],
                ]}
              />
              <p className="muted inv-small dun-meta">
                Issued by {text(run.created_by_name)} on {dateTime(run.created_at)}
                {run.notes ? ` · ${text(run.notes)}` : ''}
              </p>
              {rows.length ? (
                <Table
                  rows={rows}
                  compact
                  label={`Letters of ${text(run.number)}`}
                  pageSize={rows.length}
                  onRow={(r) => setSelected(r.id)}
                  columns={[
                    {
                      label: 'Customer',
                      render: (r) => (
                        <div className="cell-stack">
                          <strong>
                            {text(r.customer)}
                            {current?.id === r.id ? (
                              <span className="dun-sr-only"> (shown below)</span>
                            ) : null}
                          </strong>
                          <span>{r.email ? text(r.email) : 'No email address'}</span>
                        </div>
                      ),
                    },
                    { label: 'Level', render: (r) => levelLabel(r.level_no, r.level_name) },
                    { label: 'Invoices', render: (r) => fmt(r.invoice_count) },
                    { label: 'Total', render: (r) => <Amount value={r.total_amount} dash={false} /> },
                    {
                      label: 'Credit hold',
                      render: (r) =>
                        r.hold_placed ? (
                          <span className="badge red">
                            <i />
                            placed
                          </span>
                        ) : (
                          <span className="muted">—</span>
                        ),
                    },
                  ]}
                />
              ) : (
                <Empty title="No letters" body="This run has no letters." />
              )}
              {current && (
                <article className="dun-letter" aria-label={`Letter to ${current.customer}`}>
                  <div className="dun-letter-head">
                    <div>
                      <span>To</span>
                      <strong>{current.customer}</strong>
                      <em>{current.email || 'No email address on the customer'}</em>
                    </div>
                    <div>
                      <span>Subject</span>
                      <strong>{current.subject}</strong>
                    </div>
                  </div>
                  <div className="dun-letter-body" tabIndex={0} aria-label="Letter text">
                    {current.body}
                  </div>
                  <div className="dun-letter-actions">
                    <button className="button secondary small" onClick={() => print([current])}>
                      <Printer size={14} />
                      Print letter
                    </button>
                    <a className="button secondary small" href={mailtoHref(current)}>
                      <Mail size={14} />
                      Email draft
                    </a>
                    <button className="button secondary small" onClick={() => copy(current)}>
                      <Copy size={14} />
                      Copy text
                    </button>
                    <button className="button secondary small" onClick={() => onHistory(current.customer_id)}>
                      <History size={14} />
                      Customer history
                    </button>
                  </div>
                </article>
              )}
            </>
          )}
        </QueryState>
      </div>
      {run && (
        <div className="dialog-footer detail-footer">
          <button className="button secondary" disabled={!letters.length} onClick={() => print(letters)}>
            <Printer size={15} />
            Print all letters
          </button>
          <button className="button secondary" disabled={downloading} onClick={exportCsv}>
            <Download size={15} />
            CSV
          </button>
          <span className="grow" />
          <button className="button secondary" onClick={onClose}>
            Close
          </button>
        </div>
      )}
    </Overlay>
  );
}
