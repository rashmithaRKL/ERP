import { useState } from 'react';
import { MapPin, Pencil, Plus, Store, Tag } from 'lucide-react';
import { useWorkspace } from '../../app/workspace';
import { Badge, Empty, FormDialog, lookupField } from '../../components';
import type { FormSpec } from '../../components';
import { text, today } from '../../lib/format';
import { QueryState } from '../inventory/shared';
import { KIND_LABELS, useBranchCommand, useBranches } from './api';
import type { Branch, Hours } from './api';

export const DAYS = ['mon', 'tue', 'wed', 'thu', 'fri', 'sat', 'sun'] as const;
const DAY_LABELS: Record<string, string> = {
  mon: 'Mon',
  tue: 'Tue',
  wed: 'Wed',
  thu: 'Thu',
  fri: 'Fri',
  sat: 'Sat',
  sun: 'Sun',
};

/** Opening hours in one line: "Daily 07:00–20:00" when every day is the same, else day by day; closed days left out. */
export function hoursText(hours: Record<string, Hours> | null | undefined) {
  if (!hours || !Object.keys(hours).length) return 'Opening hours not set';
  const spans = DAYS.map((d) => (hours[d] ? `${hours[d].open}–${hours[d].close}` : null));
  if (spans.every((s) => s && s === spans[0])) return `Daily ${spans[0]}`;
  return DAYS.filter((d) => hours[d])
    .map((d) => `${DAY_LABELS[d]} ${hours[d].open}–${hours[d].close}`)
    .join(', ');
}

/** The same opening and closing time on every day, or none when either is blank. */
export const everyDay = (open: string, close: string) =>
  open && close ? Object.fromEntries(DAYS.map((d) => [d, { open, close }])) : null;

/**
 * The Branches tab of `/branches`: every shop, central bakery and site of the company with its address, hours, receipt
 * prefix, stock and tills. An administrator opens and edits branches; the shop manager sets a branch's own price.
 */
export function BranchesTab() {
  const { user, can } = useWorkspace();
  const branches = useBranches();
  const { run } = useBranchCommand();
  const [form, setForm] = useState<FormSpec>();
  const admin = user?.role === 'ADMIN';
  const list = branches.data?.branches ?? [];
  const suppliers = list.filter((b) => b.kind === 'CENTRAL');

  function edit(branch?: Branch) {
    const first = branch?.opening_hours ? Object.values(branch.opening_hours)[0] : undefined;
    setForm({
      title: branch ? `Edit ${branch.name}` : 'Open a branch',
      description: branch
        ? undefined
        : 'A new shop gets its own site and stock room; open a till for it under Point of sale → Registers.',
      submit: branch ? 'Save branch' : 'Open branch',
      fields: [
        {
          name: 'code',
          label: 'Code',
          defaultValue: branch?.code,
          hint: 'Capitals, digits and dashes, up to 16',
        },
        { name: 'name', label: 'Name', defaultValue: branch?.name },
        {
          name: 'kind',
          label: 'Kind',
          defaultValue: branch?.kind ?? 'SHOP',
          options: Object.entries(KIND_LABELS).map(([value, label]) => ({ value, label })),
        },
        { name: 'address', label: 'Address', optional: true, defaultValue: branch?.address ?? '' },
        { name: 'phone', label: 'Phone', optional: true, defaultValue: branch?.phone ?? '' },
        { name: 'open', label: 'Opens at', type: 'time', optional: true, defaultValue: first?.open ?? '' },
        { name: 'close', label: 'Closes at', type: 'time', optional: true, defaultValue: first?.close ?? '' },
        {
          name: 'receiptPrefix',
          label: 'Receipt prefix',
          optional: true,
          defaultValue: branch?.receipt_prefix ?? '',
          hint: "Each till's receipt prefix at this branch starts with it",
        },
        {
          name: 'suppliedBy',
          label: 'Supplied by',
          optional: true,
          defaultValue: branch?.supplied_by ?? '',
          options: [
            { value: '', label: 'Nobody (bakes its own)' },
            ...suppliers.filter((s) => s.id !== branch?.id).map((s) => ({ value: s.id, label: s.name })),
          ],
        },
      ],
      run: (v, key) => {
        const body = {
          code: v.code.trim().toUpperCase(),
          name: v.name.trim(),
          kind: v.kind,
          address: v.address.trim() || null,
          phone: v.phone.trim() || null,
          openingHours: everyDay(v.open, v.close),
          receiptPrefix: v.receiptPrefix.trim().toUpperCase() || null,
          suppliedBy: v.suppliedBy || null,
        };
        return branch
          ? run(
              `/branches/${branch.id}`,
              { ...body, stockWarehouseId: branch.stock_warehouse_id, active: branch.active },
              'Branch saved.',
              key,
            )
          : run('/branches', body, 'Branch opened.', key);
      },
    });
  }

  function price(branch: Branch) {
    setForm({
      title: `Price at ${branch.name}`,
      description: "This branch's own till price; the other branches keep the price book's price.",
      submit: 'Save price',
      fields: [
        lookupField('itemId', 'Product', 'items', { type: 'FINISHED_GOOD', active: true }),
        { name: 'unit', label: 'Unit', defaultValue: 'pcs' },
        { name: 'price', label: 'Price (Rs.)', type: 'number', min: '0', step: '0.01' },
        { name: 'effectiveFrom', label: 'From', type: 'date', defaultValue: today() },
        { name: 'effectiveTo', label: 'To', type: 'date', optional: true },
      ],
      run: (v, key) =>
        run(
          `/branches/${branch.id}/prices`,
          {
            itemId: v.itemId,
            unit: v.unit.trim(),
            price: v.price,
            effectiveFrom: v.effectiveFrom,
            effectiveTo: v.effectiveTo || null,
          },
          'Branch price saved.',
          key,
        ),
    });
  }

  return (
    <div className="branch-tab">
      {admin && (
        <div className="bake-toolbar">
          <span className="bake-spacer" />
          <button type="button" className="button primary" onClick={() => edit()}>
            <Plus size={14} />
            Open a branch
          </button>
        </div>
      )}
      <QueryState pending={branches.isPending} error={branches.error} retry={() => void branches.refetch()}>
        {list.length === 0 ? (
          <Empty title="No branches yet" body="Every site of the workspace is a branch." />
        ) : (
          <div className="branch-cards" role="list" aria-label="Branches">
            {list.map((b) => (
              <article key={b.id} className="branch-card" role="listitem">
                <header>
                  <Store size={16} />
                  <strong>{b.name}</strong>
                  <Badge value={KIND_LABELS[b.kind] ?? b.kind} />
                  {b.is_default && <small>default</small>}
                  {!b.active && <small className="acc-attention">closed</small>}
                </header>
                <p>
                  <MapPin size={13} /> {b.address || 'No address'}
                  {b.phone ? ` · ${b.phone}` : ''}
                </p>
                <p>{hoursText(b.opening_hours)}</p>
                <dl>
                  <dt>Code</dt>
                  <dd>{b.code}</dd>
                  <dt>Receipt prefix</dt>
                  <dd>{b.receipt_prefix || '—'}</dd>
                  <dt>Stock</dt>
                  <dd>{text(b.stock_warehouse_name) || '—'}</dd>
                  <dt>Tills</dt>
                  <dd>
                    {b.registers.length
                      ? b.registers.map((r) => `${r.code} (${r.receipt_prefix})`).join(', ')
                      : 'None'}
                  </dd>
                  {b.supplied_by_name && (
                    <>
                      <dt>Supplied by</dt>
                      <dd>{b.supplied_by_name}</dd>
                    </>
                  )}
                </dl>
                <footer>
                  {admin && (
                    <button type="button" className="text-button" onClick={() => edit(b)}>
                      <Pencil size={13} />
                      Edit
                    </button>
                  )}
                  {can('SALES') && !branches.data?.simple && (
                    <button type="button" className="text-button" onClick={() => price(b)}>
                      <Tag size={13} />
                      Branch price
                    </button>
                  )}
                </footer>
              </article>
            ))}
          </div>
        )}
      </QueryState>
      {form && <FormDialog spec={form} onClose={() => setForm(undefined)} onSuccess={() => {}} />}
    </div>
  );
}
