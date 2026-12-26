import { useRef, useState } from 'react';
import { useStateData } from '../../app/workspace';
import { Empty } from '../../components';
import type { BranchesSummary } from '../../lib/api';
import { date, fmt, money, num } from '../../lib/format';
import { newRequestKey } from '../../lib/idempotency';
import { QueryState } from '../inventory/shared';
import { branchChoices } from '../overview/business';
import { REASONS, defaultChoice, leftoverLines, useLeftovers, useWasteCommand } from './api';
import type { Choice, LeftoverLot, Leftovers } from './api';

const addDays = (day: string, days: number) => {
  const d = new Date(`${day}T12:00:00Z`);
  d.setUTCDate(d.getUTCDate() + days);
  return d.toISOString().substring(0, 10);
};

/**
 * The Leftovers tab of `/waste` (SALES and ADMIN): at the end of the day, every lot at the shop whose last sellable day
 * has come. Each is wasted with a reason (posted at its cost to "Waste and shrinkage"), marked down for tomorrow with
 * its day-old rule, or kept one more day; part of a carried-over lot can be wasted first.
 */
export function LeftoversTab({ today }: { today: string }) {
  const [day, setDay] = useState(today);
  // V132: with two or more branches, each shop records its own leftovers.
  const branches = branchChoices(useStateData().branches);
  const [warehouse, setWarehouse] = useState('');
  const leftovers = useLeftovers(day, true, warehouse);
  const data = leftovers.data;
  return (
    <div className="waste-tab">
      <div className="bake-toolbar">
        <label className="field">
          <span>Business day</span>
          <input
            type="date"
            value={day}
            min={addDays(today, -7)}
            max={today}
            onChange={(e) => setDay(e.target.value || today)}
          />
        </label>
        <WasteBranchPicker
          branches={branches}
          value={warehouse || (data?.warehouse_id ?? '')}
          onChange={setWarehouse}
        />
        {data?.warehouse_name && branches.length < 2 && (
          <span className="bake-chip">{data.warehouse_name}</span>
        )}
      </div>
      <QueryState
        pending={leftovers.isPending}
        error={leftovers.error}
        retry={() => void leftovers.refetch()}
      >
        {data && <LeftoverForm key={`${data.date}:${data.lines.length}`} data={data} />}
      </QueryState>
    </div>
  );
}

/** The branch whose shop's waste is shown (its stock warehouse); hidden with one branch. */
export function WasteBranchPicker({
  branches,
  value,
  onChange,
  all = false,
}: {
  branches: BranchesSummary['list'];
  value: string;
  onChange: (warehouseId: string) => void;
  all?: boolean;
}) {
  const shops = branches.filter((b) => b.stock_warehouse_id);
  if (shops.length < 2) return null;
  return (
    <label className="field">
      <span>Branch</span>
      <select value={value} onChange={(e) => onChange(e.target.value)}>
        {all && <option value="">All branches</option>}
        {shops.map((b) => (
          <option key={b.id} value={b.stock_warehouse_id ?? ''}>
            {b.name}
          </option>
        ))}
      </select>
    </label>
  );
}

function LeftoverForm({ data }: { data: Leftovers }) {
  const { run, busy } = useWasteCommand();
  const key = useRef(newRequestKey());
  const [choices, setChoices] = useState<Record<string, Choice>>(() =>
    Object.fromEntries(data.lines.map((l) => [l.lot_id, defaultChoice(l)])),
  );
  const [notes, setNotes] = useState('');
  const [error, setError] = useState('');
  if (!data.warehouse_id)
    return (
      <Empty
        title="Choose the shop first"
        body="Set the shop whose leftovers are recorded in the Settings tab (or open a till register)."
      />
    );
  const set = (lot: string, patch: Partial<Choice>) =>
    setChoices((c) => ({ ...c, [lot]: { ...c[lot], ...patch } }));
  let wasteValue = 0;
  for (const lot of data.lines) {
    const c = choices[lot.lot_id];
    if (c?.action === 'WASTE') wasteValue += num(lot.value);
    else if (c?.action && num(lot.quantity) > 0)
      wasteValue += (num(lot.value) * Math.min(num(c.waste), num(lot.quantity))) / num(lot.quantity);
  }
  async function record() {
    try {
      const lines = leftoverLines(data.lines, choices);
      if (!lines.length) throw new Error('Choose what to do with at least one lot.');
      await run(
        '/waste/leftovers',
        { date: data.date, warehouseId: data.warehouse_id, notes: notes.trim() || null, lines },
        'Leftovers recorded.',
        key.current,
      );
      key.current = newRequestKey();
      setError('');
    } catch (err) {
      setError((err as Error).message);
    }
  }
  return (
    <>
      <div className="summary-strip waste-strip">
        <div>
          <span>Lots left</span>
          <strong>{fmt(data.lots)}</strong>
        </div>
        <div>
          <span>Units</span>
          <strong>{fmt(data.units, 1)}</strong>
        </div>
        <div>
          <span>At cost</span>
          <strong>{money(data.value)}</strong>
        </div>
        <div>
          <span>To waste now</span>
          <strong className={wasteValue ? 'acc-attention' : undefined}>{money(wasteValue)}</strong>
        </div>
      </div>
      {data.lines.length === 0 ? (
        <Empty
          title={data.date === data.today ? 'Nothing left over yet' : 'No leftovers that day'}
          body="Lots show here on their last sellable day: the expiry date, or the bake day plus the recipe's shelf life."
        />
      ) : (
        <div className="waste-list" role="list" aria-label="Leftover lots">
          {data.lines.map((lot) => (
            <LeftoverRow
              key={lot.lot_id}
              lot={lot}
              choice={choices[lot.lot_id]}
              disabled={busy}
              onChange={(patch) => set(lot.lot_id, patch)}
            />
          ))}
        </div>
      )}
      {data.lines.length > 0 && (
        <div className="waste-actions">
          <label className="field">
            <span>Notes</span>
            <input value={notes} maxLength={500} onChange={(e) => setNotes(e.target.value)} />
          </label>
          <button type="button" className="button primary" disabled={busy} onClick={() => void record()}>
            Record leftovers
          </button>
        </div>
      )}
      {error && (
        <div className="form-error" role="alert">
          {error}
        </div>
      )}
      {(data.records ?? []).length > 0 && (
        <p className="bake-note">
          Recorded this day:{' '}
          {(data.records ?? [])
            .map(
              (r) =>
                `${r.number} (${money(r.waste_value)} wasted, ${fmt(r.markdown_quantity, 1)} marked down)`,
            )
            .join(', ')}
        </p>
      )}
    </>
  );
}

function LeftoverRow({
  lot,
  choice,
  disabled,
  onChange,
}: {
  lot: LeftoverLot;
  choice: Choice;
  disabled: boolean;
  onChange: (patch: Partial<Choice>) => void;
}) {
  const carry = choice.action === 'MARKDOWN' || choice.action === 'KEEP';
  const id = `left-${lot.lot_id}`;
  return (
    <div className="waste-row" role="listitem">
      <div className="waste-row-name">
        <strong>{lot.name}</strong>
        <small>
          {lot.lot_number} · {fmt(lot.quantity, 3)} {lot.uom} · {money(lot.value)}
          {lot.days_over > 0 && (
            <em className="acc-attention">
              {` · ${fmt(lot.days_over)} ${lot.days_over === 1 ? 'day' : 'days'} over`}
            </em>
          )}
          {lot.carried && <em> · already carried over</em>}
        </small>
      </div>
      <fieldset className="waste-choice" disabled={disabled}>
        <legend className="sr-only">What to do with {lot.name}</legend>
        <label>
          <input
            type="radio"
            name={id}
            checked={choice.action === 'WASTE'}
            onChange={() => onChange({ action: 'WASTE' })}
          />
          Waste
        </label>
        <label title={lot.markdown ? undefined : 'No day-old markdown rule covers this product'}>
          <input
            type="radio"
            name={id}
            disabled={!lot.markdown || lot.carried}
            checked={choice.action === 'MARKDOWN'}
            onChange={() => onChange({ action: 'MARKDOWN' })}
          />
          {lot.markdown
            ? `Mark down −${fmt(lot.markdown.percent, 0)}% to ${date(lot.markdown.sellable_until)}`
            : 'Mark down'}
        </label>
        <label>
          <input
            type="radio"
            name={id}
            disabled={!lot.can_keep}
            checked={choice.action === 'KEEP'}
            onChange={() => onChange({ action: 'KEEP' })}
          />
          Keep to {date(lot.keep_until)}
        </label>
        <label>
          <input type="radio" name={id} checked={!choice.action} onChange={() => onChange({ action: '' })} />
          Later
        </label>
      </fieldset>
      <div className="waste-row-detail">
        {carry && (
          <label className="field">
            <span>Waste first ({lot.uom})</span>
            <input
              inputMode="decimal"
              value={choice.waste}
              placeholder="0"
              disabled={disabled}
              onChange={(e) => onChange({ waste: e.target.value })}
            />
          </label>
        )}
        {(choice.action === 'WASTE' || (carry && num(choice.waste) > 0)) && (
          <label className="field">
            <span>Reason</span>
            <select
              value={choice.reason}
              disabled={disabled}
              onChange={(e) => onChange({ reason: e.target.value })}
            >
              {Object.entries(REASONS).map(([value, label]) => (
                <option key={value} value={value}>
                  {label}
                </option>
              ))}
            </select>
          </label>
        )}
      </div>
    </div>
  );
}
