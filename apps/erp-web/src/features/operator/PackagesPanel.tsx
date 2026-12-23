import type { UseQueryResult } from '@tanstack/react-query';
import { Plus } from 'lucide-react';
import { Badge, Empty, Panel, Table } from '../../components';
import { fmt, num, text } from '../../lib/format';
import { QueryState } from '../inventory/shared';
import { seatsLabel } from '../subscription/subscription';
import type { Plan } from './api';
import { ModuleChips } from './ModulePicker';

/** Packages (subscription plans): the section sets, seat limits and trials offered to clients. */
export function PackagesPanel({
  plans,
  onEdit,
}: {
  plans: UseQueryResult<Plan[], Error>;
  onEdit: (plan: Plan | null) => void;
}) {
  const list = plans.data ?? [];
  return (
    <Panel
      title="Packages"
      subtitle="Ready-made section sets for new clients. A client can also get its own sections."
      action={
        <button
          className="button primary"
          disabled={plans.isPending || plans.isError}
          onClick={() => onEdit(null)}
        >
          <Plus size={16} aria-hidden="true" /> New package
        </button>
      }
    >
      <QueryState pending={plans.isPending} error={plans.error} retry={() => void plans.refetch()}>
        {list.length ? (
          <Table
            label="Packages"
            rows={list.map((plan) => ({
              id: plan.code,
              name: plan.name,
              active: plan.active,
              system: plan.system,
              seatLimit: plan.seatLimit,
              trialDays: plan.trialDays,
            }))}
            columns={[
              {
                label: 'Package',
                key: 'name',
                render: (row) => (
                  <div className="cell-stack">
                    <strong>{text(row.name)}</strong>
                    <small>
                      {row.id}
                      {row.system ? ' · System package' : ''}
                    </small>
                  </div>
                ),
              },
              { label: 'Status', render: (row) => <Badge value={row.active ? 'ACTIVE' : 'INACTIVE'} /> },
              {
                label: 'Sections',
                className: 'notes-cell',
                render: (row) => (
                  <ModuleChips codes={list.find((plan) => plan.code === row.id)?.modules ?? []} />
                ),
              },
              {
                label: 'Users',
                render: (row) => seatsLabel(null, row.seatLimit === null ? null : num(row.seatLimit)),
              },
              {
                label: 'Trial',
                render: (row) => (row.trialDays === null ? 'No trial' : `${fmt(row.trialDays)} days`),
              },
              {
                label: 'Actions',
                render: (row) =>
                  !row.system && (
                    <button
                      className="button secondary small"
                      aria-label={`Edit ${text(row.name)}`}
                      onClick={() => onEdit(list.find((plan) => plan.code === row.id) ?? null)}
                    >
                      Edit
                    </button>
                  ),
              },
            ]}
          />
        ) : (
          <Empty title="No packages" body="Create a package to add clients." />
        )}
      </QueryState>
    </Panel>
  );
}
