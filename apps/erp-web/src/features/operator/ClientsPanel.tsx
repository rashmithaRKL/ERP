import { useDeferredValue, useState } from 'react';
import { Plus } from 'lucide-react';
import { Badge, Empty, Panel, Table } from '../../components';
import type { Row } from '../../lib/api';
import { num, text } from '../../lib/format';
import { Tabs } from '../../motion/motion';
import { dateTime, SearchBox } from '../inventory/shared';
import { PageFooter, PageState, useCursorPage } from '../lists/cursorPage';
import { seatsLabel } from '../subscription/subscription';
import { operatorKey, operatorRequest } from './api';
import type { WorkspaceSummary } from './api';
import { ModuleChips, ModulesSource } from './ModulePicker';

const pageSize = 25;
const statuses = [
  { value: '', label: 'All' },
  { value: 'ACTIVE', label: 'Active' },
  { value: 'SUSPENDED', label: 'Suspended' },
];

/** `lastActivityAt`: the later of the client's newest audit entry and newest user sign-in (V113). */
export function lastActivity(at: string | null) {
  return at ? dateTime(at) : 'No activity yet';
}

const summary = (row: Row) => row as unknown as WorkspaceSummary;

/** The clients list. `q` and `status` go to the API and also filter the loaded page. */
export function ClientsPanel({
  onOpen,
  onAdd,
  canAdd,
  setupError,
  retrySetup,
}: {
  onOpen: (id: string) => void;
  onAdd: () => void;
  canAdd: boolean;
  setupError: Error | null;
  retrySetup: () => void;
}) {
  const [search, setSearch] = useState('');
  const [status, setStatus] = useState('');
  const q = useDeferredValue(search.trim());
  const paged = useCursorPage(
    [...operatorKey, 'workspaces'],
    '/operator/workspaces',
    { q, status },
    pageSize,
    true,
    'cursor',
    operatorRequest,
  );
  const needle = q.toLowerCase();
  const rows = paged.rows.filter(
    (row) =>
      (!status || row.status === status) &&
      (!needle || [row.name, row.planName, row.id].some((v) => text(v).toLowerCase().includes(needle))),
  );
  return (
    <Panel
      title="Clients"
      subtitle="Every business using DexLanka, its sections and its sign-in activity."
      action={
        <button className="button primary" disabled={!canAdd} onClick={onAdd}>
          <Plus size={16} aria-hidden="true" /> Add client
        </button>
      }
    >
      {setupError && (
        <div className="form-error server-error" role="alert">
          {setupError.message}
          <button className="button secondary small" onClick={retrySetup}>
            Retry
          </button>
        </div>
      )}
      <div className="op-toolbar">
        <SearchBox value={search} onChange={setSearch} placeholder="Search clients…" />
        <Tabs label="Client status" compact items={statuses} value={status} onChange={setStatus} />
      </div>
      <PageState paged={paged}>
        {rows.length ? (
          <Table
            label="Clients"
            rows={rows}
            compact
            pageSize={pageSize}
            onRow={(row) => onOpen(row.id)}
            columns={[
              {
                label: 'Client',
                key: 'name',
                render: (row) => (
                  <div className="cell-stack">
                    <strong>{text(row.name)}</strong>
                    <small>{text(row.planName)}</small>
                  </div>
                ),
              },
              { label: 'Status', render: (row) => <Badge value={row.status} /> },
              {
                label: 'Sections',
                className: 'notes-cell',
                render: (row) => (
                  <div className="cell-stack">
                    <ModuleChips codes={summary(row).modules} />
                    <ModulesSource source={summary(row).modulesSource} />
                  </div>
                ),
              },
              {
                label: 'Users',
                render: (row) =>
                  seatsLabel(num(row.seatsUsed), row.seatLimit === null ? null : num(row.seatLimit)),
              },
              {
                label: 'Last activity',
                render: (row) => lastActivity(summary(row).lastActivityAt),
              },
            ]}
          />
        ) : (
          <Empty
            title={q || status ? 'No matching clients' : 'No clients yet'}
            body={q || status ? 'Try another search or status.' : 'Add a client to get started.'}
          />
        )}
      </PageState>
      <PageFooter paged={paged} label="clients" />
    </Panel>
  );
}
