import { useState } from 'react';
import { AnimatePresence } from 'motion/react';
import { Trash2 } from 'lucide-react';
import { Empty, Table } from '../../components';
import type { Row } from '../../lib/api';
import { date, fmt, money, text } from '../../lib/format';
import { PageFooter, PageState, useCursorPage } from '../lists/cursorPage';
import { ReasonDialog } from './ReasonDialog';
import { BANKING } from './api';

/** The account's statement imports (keyset-paged); one is deleted (with a reason) while none of its lines is matched. */
export function ImportsView({ accountId, writable }: { accountId: string; writable: boolean }) {
  const paged = useCursorPage(
    [BANKING, 'imports', accountId],
    `/banking/accounts/${encodeURIComponent(accountId)}/imports`,
    {},
    25,
  );
  const [deleting, setDeleting] = useState<Row>();
  return (
    <>
      <PageState paged={paged}>
        {paged.rows.length === 0 ? (
          <Empty
            title="No statements imported"
            body="Use Import statement to read a CSV from your online banking."
          />
        ) : (
          <Table
            compact
            label="Statement imports"
            rows={paged.rows}
            columns={[
              {
                label: 'Import',
                render: (row) => (
                  <div className="cell-stack">
                    <strong>{text(row.number)}</strong>
                    <span>{text(row.file_name)}</span>
                  </div>
                ),
              },
              {
                label: 'Period',
                render: (row) => `${date(row.period_from)} – ${date(row.period_to)}`,
              },
              {
                label: 'Lines',
                render: (row) =>
                  `${fmt(row.line_count)} imported · ${fmt(row.skipped_count)} skipped · ${fmt(row.matched_lines)} matched`,
              },
              {
                label: 'Net',
                render: (row) => <span className="acc-amount">{money(row.total_amount)}</span>,
              },
              {
                label: 'Status',
                render: (row) =>
                  row.status === 'DELETED' ? (
                    <span className="badge red" title={text(row.delete_reason)}>
                      <i />
                      deleted
                    </span>
                  ) : (
                    <button
                      type="button"
                      className="button secondary small"
                      disabled={!writable || Number(row.matched_lines) > 0 || Number(row.journal_lines) > 0}
                      title={
                        Number(row.matched_lines) > 0 || Number(row.journal_lines) > 0
                          ? 'Unmatch its lines (and cancel their journals) first'
                          : undefined
                      }
                      onClick={() => setDeleting(row)}
                    >
                      <Trash2 size={13} /> Delete
                    </button>
                  ),
              },
            ]}
          />
        )}
        <PageFooter paged={paged} label="imports" />
      </PageState>
      <AnimatePresence>
        {deleting && (
          <ReasonDialog
            title={`Delete import ${text(deleting.number)}`}
            subtitle="Its statement lines are removed; the import stays in the history."
            action="Delete import"
            url={`/banking/imports/${encodeURIComponent(deleting.id)}/delete`}
            success="Import deleted."
            onClose={() => setDeleting(undefined)}
          />
        )}
      </AnimatePresence>
    </>
  );
}
