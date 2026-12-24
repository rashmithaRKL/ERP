import { useRef, useState } from 'react';
import type { FormEvent } from 'react';
import { Pencil, Plus, Trash2 } from 'lucide-react';
import { useWorkspace } from '../../app/workspace';
import { Empty, Overlay } from '../../components';
import { date, fmt, num, text, today } from '../../lib/format';
import { newRequestKey } from '../../lib/idempotency';
import { QueryState } from '../inventory/shared';
import { useBakeryCommand, useBakerySettings, useCalendar } from './api';
import type { CalendarEntry } from './api';

export const DAY_KIND: Record<string, string> = {
  POYA: 'Poya day',
  HOLIDAY: 'Holiday',
  EVENT: 'Event',
  CLOSED: 'Closed',
};

export const COST_METHOD: Record<string, string> = {
  LATEST: 'Latest purchase price',
  AVERAGE: 'Average cost of stock (FIFO lots)',
  STANDARD: 'Approved standard cost',
};

/**
 * The Calendar & settings tab of `/bake-plan`: the owner's day calendar (Poya days, holidays, events and closed days,
 * each with how much busier the day is) and how suggestions are made. No weather feed: a busier or quieter day is
 * entered here.
 */
export function SettingsTab() {
  const { can } = useWorkspace();
  const calendar = useCalendar();
  const settings = useBakerySettings();
  const [adding, setAdding] = useState<CalendarEntry | 'new' | null>(null);
  const [removing, setRemoving] = useState<CalendarEntry | null>(null);
  const editor = can('PLANNER', 'SALES');
  return (
    <div className="bake-settings">
      <section className="bake-section">
        <h3>
          Calendar
          <small>
            Poya days, holidays and events change what a day sells; closed days are left out of the averages.
          </small>
        </h3>
        <QueryState pending={calendar.isPending} error={calendar.error} retry={() => void calendar.refetch()}>
          {calendar.data && (
            <>
              {calendar.data.days.length === 0 ? (
                <Empty
                  title="No special days"
                  body="Add the Poya days and holidays ahead so the plan bakes for them."
                />
              ) : (
                <ul className="bake-days">
                  {calendar.data.days.map((d) => (
                    <li key={d.day}>
                      <strong>{date(d.day)}</strong>
                      <span>
                        {d.label} <small>{DAY_KIND[d.kind] ?? d.kind}</small>
                      </span>
                      <span className="n">{d.kind === 'CLOSED' ? 'closed' : `×${fmt(d.multiplier, 2)}`}</span>
                      {editor && (
                        <span className="bake-card-actions">
                          <button
                            type="button"
                            className="icon-button"
                            aria-label={`Edit ${d.label}`}
                            onClick={() => setAdding(d)}
                          >
                            <Pencil size={14} />
                          </button>
                          <button
                            type="button"
                            className="icon-button"
                            aria-label={`Remove ${d.label}`}
                            onClick={() => setRemoving(d)}
                          >
                            <Trash2 size={14} />
                          </button>
                        </span>
                      )}
                    </li>
                  ))}
                </ul>
              )}
              {editor && (
                <button type="button" className="button secondary" onClick={() => setAdding('new')}>
                  <Plus size={15} />
                  Add a day
                </button>
              )}
            </>
          )}
        </QueryState>
      </section>
      <section className="bake-section">
        <h3>How suggestions are made</h3>
        <QueryState pending={settings.isPending} error={settings.error} retry={() => void settings.refetch()}>
          {settings.data && <SettingsForm key={JSON.stringify(settings.data)} editable={can('PLANNER')} />}
        </QueryState>
      </section>
      {adding && <DayDialog day={adding === 'new' ? null : adding} onClose={() => setAdding(null)} />}
      {removing && <RemoveDay day={removing} onClose={() => setRemoving(null)} />}
    </div>
  );
}

function SettingsForm({ editable }: { editable: boolean }) {
  const settings = useBakerySettings().data!;
  const { run, busy } = useBakeryCommand();
  const key = useRef(newRequestKey());
  const [error, setError] = useState('');
  async function submit(e: FormEvent<HTMLFormElement>) {
    e.preventDefault();
    const form = new FormData(e.currentTarget);
    const v = (name: string) => text(form.get(name)).trim();
    try {
      await run(
        '/bakery/settings',
        {
          historyWeeks: Number(v('historyWeeks')),
          bufferPct: v('bufferPct'),
          trendCapPct: v('trendCapPct'),
          soldOutUpliftPct: v('soldOutUpliftPct'),
          marginThresholdPct: v('marginThresholdPct'),
          costMethod: v('costMethod'),
          warehouseId: v('warehouseId') || null,
        },
        'Bake plan settings saved.',
        key.current,
      );
      key.current = newRequestKey();
      setError('');
    } catch (err) {
      setError((err as Error).message);
    }
  }
  const h = settings.history_imported;
  return (
    <form onSubmit={submit}>
      <fieldset className="bake-settings-grid" disabled={!editable || busy}>
        <label className="field">
          <span>Weeks of the same weekday to average</span>
          <input
            name="historyWeeks"
            type="number"
            min={2}
            max={12}
            required
            defaultValue={settings.history_weeks}
          />
        </label>
        <label className="field">
          <span>Safety buffer %</span>
          <input
            name="bufferPct"
            inputMode="decimal"
            required
            defaultValue={text(num(settings.buffer_pct))}
          />
        </label>
        <label className="field">
          <span>Largest trend allowed ± %</span>
          <input
            name="trendCapPct"
            inputMode="decimal"
            required
            defaultValue={text(num(settings.trend_cap_pct))}
          />
        </label>
        <label className="field">
          <span>Uplift after a sell-out %</span>
          <input
            name="soldOutUpliftPct"
            inputMode="decimal"
            required
            defaultValue={text(num(settings.sold_out_uplift_pct))}
          />
        </label>
        <label className="field">
          <span>Target margin %</span>
          <input
            name="marginThresholdPct"
            inputMode="decimal"
            required
            defaultValue={text(num(settings.margin_threshold_pct))}
          />
        </label>
        <label className="field">
          <span>Ingredient cost</span>
          <select name="costMethod" defaultValue={settings.cost_method}>
            {Object.entries(COST_METHOD).map(([value, label]) => (
              <option key={value} value={value}>
                {label}
              </option>
            ))}
          </select>
        </label>
        <label className="field">
          <span>Bake into</span>
          <select name="warehouseId" defaultValue={settings.warehouse_id ?? ''}>
            <option value="">{settings.bake_warehouse_id ? 'The shop with the till' : 'Choose…'}</option>
            {settings.warehouses.map((w) => (
              <option key={w.id} value={w.id}>
                {text(w.name)}
              </option>
            ))}
          </select>
        </label>
      </fieldset>
      <p className="bake-note">
        Suggestion = average of the same weekday (unusual days left out) × trend × day calendar, plus the
        buffer and the cake orders due, less the stock still good that day; rounded up to the batch.
        {h.days > 0 &&
          ` Includes ${fmt(h.days)} days of imported sales (${date(h.first)} to ${date(h.last)}).`}
      </p>
      {error && (
        <div className="form-error" role="alert">
          {error}
        </div>
      )}
      {editable && (
        <button className="button primary" disabled={busy}>
          Save settings
        </button>
      )}
    </form>
  );
}

function DayDialog({ day, onClose }: { day: CalendarEntry | null; onClose: () => void }) {
  const { run, busy } = useBakeryCommand();
  const key = useRef(newRequestKey());
  const [kind, setKind] = useState(day?.kind ?? 'POYA');
  const [error, setError] = useState('');
  async function submit(e: FormEvent<HTMLFormElement>) {
    e.preventDefault();
    const form = new FormData(e.currentTarget);
    const v = (name: string) => text(form.get(name)).trim();
    try {
      await run(
        '/bakery/calendar',
        { date: v('date'), kind, label: v('label'), multiplier: kind === 'CLOSED' ? '0' : v('multiplier') },
        'Calendar day saved.',
        key.current,
      );
      onClose();
    } catch (err) {
      setError((err as Error).message);
    }
  }
  return (
    <Overlay
      title={day ? `${day.label}` : 'Add a day'}
      subtitle="How much busier than a usual day of the same weekday: 1.3 bakes 30% more, 0.8 bakes 20% less."
      onClose={() => !busy && onClose()}
    >
      <form onSubmit={submit}>
        <div className="bake-dialog">
          <label className="field">
            <span>Day</span>
            <input
              name="date"
              type="date"
              required
              min={today()}
              readOnly={!!day}
              defaultValue={day?.day ?? ''}
            />
          </label>
          <label className="field">
            <span>Kind</span>
            <select value={kind} onChange={(e) => setKind(e.target.value)}>
              {Object.entries(DAY_KIND).map(([value, label]) => (
                <option key={value} value={value}>
                  {label}
                </option>
              ))}
            </select>
          </label>
          <label className="field">
            <span>Name</span>
            <input
              name="label"
              required
              maxLength={80}
              placeholder="Vesak Poya"
              defaultValue={day?.label ?? ''}
            />
          </label>
          {kind !== 'CLOSED' && (
            <label className="field">
              <span>Busier ×</span>
              <input
                name="multiplier"
                required
                inputMode="decimal"
                pattern="[0-5](\.[0-9]{1,6})?"
                defaultValue={day ? text(num(day.multiplier)) : '1.3'}
              />
            </label>
          )}
          {error && (
            <div className="form-error" role="alert">
              {error}
            </div>
          )}
        </div>
        <div className="dialog-footer">
          <button type="button" className="button secondary" disabled={busy} onClick={onClose}>
            Cancel
          </button>
          <button className="button primary" disabled={busy}>
            Save day
          </button>
        </div>
      </form>
    </Overlay>
  );
}

function RemoveDay({ day, onClose }: { day: CalendarEntry; onClose: () => void }) {
  const { run, busy } = useBakeryCommand();
  const key = useRef(newRequestKey());
  const [error, setError] = useState('');
  async function submit(e: FormEvent) {
    e.preventDefault();
    try {
      await run(`/bakery/calendar/${day.day}/remove`, {}, 'Calendar day removed.', key.current);
      onClose();
    } catch (err) {
      setError((err as Error).message);
    }
  }
  return (
    <Overlay
      title={`Remove ${day.label}?`}
      subtitle={`${date(day.day)} goes back to a usual day.`}
      onClose={() => !busy && onClose()}
    >
      <form onSubmit={submit}>
        {error && (
          <div className="form-error" role="alert">
            {error}
          </div>
        )}
        <div className="dialog-footer">
          <button type="button" className="button secondary" disabled={busy} onClick={onClose}>
            Keep it
          </button>
          <button className="button primary danger" disabled={busy}>
            Remove
          </button>
        </div>
      </form>
    </Overlay>
  );
}
