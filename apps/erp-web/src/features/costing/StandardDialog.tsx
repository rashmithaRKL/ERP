import { useRef, useState } from 'react';
import type { FormEvent } from 'react';
import { LoaderCircle } from 'lucide-react';
import { useStateData } from '../../app/workspace';
import { Overlay } from '../../components';
import type { Row } from '../../lib/api';
import { fmt, money, text, today } from '../../lib/format';
import { newRequestKey } from '../../lib/idempotency';
import { QueryState } from '../inventory/shared';
import { useCostingCommand, useProposal } from './api';

const MANUFACTURED_TYPES = ['FINISHED_GOOD', 'SEMI_FINISHED'];

/**
 * New standard cost version, or edit (recompute) a draft. A finished or semi-finished item with an approved BOM gets a
 * manufactured standard (BOM revision, routing, lot size, expected scrap); anything else a purchased standard price,
 * entered or proposed from the last approved purchase or the average cost of stock. One idempotency key per opening.
 */
export function StandardDialog({
  draft,
  itemId: presetItem,
  onClose,
  onSaved,
}: {
  /** The draft being edited (its item and kind are fixed). */
  draft?: Row;
  itemId?: string;
  onClose: () => void;
  onSaved: (id: string) => void;
}) {
  const data = useStateData();
  const { run, busy } = useCostingCommand();
  const key = useRef(newRequestKey());
  const [itemId, setItemId] = useState(text(draft?.item_id ?? presetItem ?? ''));
  const proposal = useProposal(itemId);
  const p = proposal.data;
  const [error, setError] = useState('');
  const [source, setSource] = useState(text(draft?.price_source) || 'MANUAL');
  const items = (data.items ?? [])
    .filter((i) => i.active !== false && text(i.type) !== 'SPARE_PART')
    .sort((a, b) => text(a.sku).localeCompare(text(b.sku)));
  const kind = draft ? text(draft.kind) : (p?.kind ?? '');

  async function submit(e: FormEvent<HTMLFormElement>) {
    e.preventDefault();
    const form = new FormData(e.currentTarget);
    const value = (name: string) => {
      const v = text(form.get(name)).trim();
      return v === '' ? null : v;
    };
    const body =
      kind === 'MANUFACTURED'
        ? {
            itemId,
            kind,
            effectiveFrom: value('effectiveFrom'),
            bomId: value('bomId'),
            routingId: value('routingId'),
            lotSize: value('lotSize'),
            scrapPct: value('scrapPct'),
            notes: value('notes') ?? '',
          }
        : {
            itemId,
            kind,
            effectiveFrom: value('effectiveFrom'),
            priceSource: source,
            unitCost: source === 'MANUAL' ? value('unitCost') : null,
            notes: value('notes') ?? '',
          };
    setError('');
    try {
      const saved = await run(
        draft ? `/costing/standards/${draft.id}` : '/costing/standards',
        body,
        draft ? 'Draft recomputed.' : 'Standard cost drafted.',
        key.current,
      );
      onSaved(saved.id);
      onClose();
    } catch (err) {
      setError((err as Error).message);
    }
  }

  const proposals: [string, string, unknown][] = p
    ? [
        ['MANUAL', 'Enter a price', null],
        ['LAST_PURCHASE', 'Last approved purchase', p.last_purchase_price],
        ['AVERAGE', 'Average cost of stock', p.average_cost],
      ]
    : [];
  return (
    <Overlay
      title={draft ? `Edit ${text(draft.number)}` : 'New standard cost'}
      subtitle="Saved as a draft and computed now. Approve it to put it in effect; approved versions never change."
      onClose={() => !busy && onClose()}
    >
      <form onSubmit={submit}>
        <div className="cst-form">
          <div className="cst-form-grid">
            <label className="field cst-wide">
              <span>Item</span>
              <select
                required
                value={itemId}
                disabled={!!draft}
                onChange={(e) => {
                  setItemId(e.target.value);
                  setError('');
                }}
              >
                <option value="">Choose an item…</option>
                {items.map((i) => (
                  <option key={i.id} value={i.id}>
                    {text(i.sku)} · {text(i.name)}
                  </option>
                ))}
              </select>
            </label>
            {itemId && (
              <QueryState
                pending={proposal.isPending}
                error={proposal.error}
                retry={() => proposal.refetch()}
              >
                {p && (
                  <>
                    <p className="cst-note cst-wide">
                      {kind === 'MANUFACTURED'
                        ? 'Manufactured: material from the BOM at standard prices, setup and run minutes at work-center standard rates, overhead and expected scrap.'
                        : MANUFACTURED_TYPES.includes(text(p.item.type))
                          ? 'This item has no approved BOM, so it gets a purchased standard price.'
                          : 'Purchased: a standard price per base unit.'}
                      {p.in_effect
                        ? ` In effect now: ${p.in_effect.number} at ${money(p.in_effect.unit_cost)} from ${p.in_effect.effective_from}.`
                        : ' No standard is in effect now.'}
                    </p>
                    <label className="field">
                      <span>Effective from</span>
                      <input
                        type="date"
                        name="effectiveFrom"
                        required
                        defaultValue={text(draft?.effective_from) || today()}
                      />
                    </label>
                    {kind === 'MANUFACTURED' ? (
                      <>
                        <label className="field">
                          <span>BOM revision</span>
                          <select name="bomId" defaultValue={text(draft?.bom_id ?? p.default_bom_id)}>
                            {p.boms.map((b) => (
                              <option key={b.id} value={b.id}>
                                {text(b.revision)} · output {fmt(b.output_qty)} · yield{' '}
                                {fmt(Number(b.yield_factor) * 100, 1)} %
                              </option>
                            ))}
                          </select>
                        </label>
                        <label className="field">
                          <span>Routing</span>
                          <select
                            name="routingId"
                            defaultValue={text(draft?.routing_id ?? p.current_routing_id ?? '')}
                          >
                            <option value="">
                              {p.routings.length ? 'The current routing' : 'No routing (material only)'}
                            </option>
                            {p.routings.map((r) => (
                              <option key={r.id} value={r.id}>
                                {text(r.revision)} · {text(r.number)}
                                {r.current ? ' · current' : ''}
                              </option>
                            ))}
                          </select>
                        </label>
                        <label className="field">
                          <span>Standard lot size</span>
                          <input
                            name="lotSize"
                            inputMode="decimal"
                            pattern="[0-9]+(\.[0-9]{1,6})?"
                            placeholder={`${fmt(p.default_lot_size)} (BOM output)`}
                            defaultValue={draft?.lot_size == null ? '' : text(Number(draft.lot_size))}
                          />
                          <em>Good units one setup is spread over.</em>
                        </label>
                        <label className="field">
                          <span>Expected scrap %</span>
                          <input
                            name="scrapPct"
                            inputMode="decimal"
                            pattern="[0-9]{1,2}(\.[0-9]{1,6})?"
                            placeholder="0"
                            defaultValue={draft?.scrap_pct == null ? '' : text(Number(draft.scrap_pct))}
                          />
                          <em>On top of the BOM yield.</em>
                        </label>
                      </>
                    ) : (
                      <>
                        <fieldset className="cst-sources cst-wide">
                          <legend>Price</legend>
                          {proposals.map(([value, label, amount]) => (
                            <label key={value}>
                              <input
                                type="radio"
                                name="priceSource"
                                value={value}
                                checked={source === value}
                                disabled={value !== 'MANUAL' && amount == null}
                                onChange={() => setSource(value)}
                              />
                              <span>
                                {label}
                                {value !== 'MANUAL' && (
                                  <small>{amount == null ? 'none yet' : money(amount)}</small>
                                )}
                              </span>
                            </label>
                          ))}
                        </fieldset>
                        {source === 'MANUAL' && (
                          <label className="field">
                            <span>Standard price per {text(p.item.uom)}</span>
                            <input
                              name="unitCost"
                              required
                              inputMode="decimal"
                              pattern="[0-9]+(\.[0-9]{1,6})?"
                              defaultValue={
                                draft?.unit_cost != null && text(draft.price_source) === 'MANUAL'
                                  ? text(Number(draft.unit_cost))
                                  : text(p.item_standard_cost ?? '')
                              }
                            />
                          </label>
                        )}
                      </>
                    )}
                    <label className="field cst-wide">
                      <span>Notes</span>
                      <textarea name="notes" rows={2} maxLength={2000} defaultValue={text(draft?.notes)} />
                    </label>
                  </>
                )}
              </QueryState>
            )}
          </div>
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
          <button className="button primary" disabled={busy || !p}>
            {busy && <LoaderCircle className="spin" size={15} />}
            {draft ? 'Recompute draft' : 'Save draft'}
          </button>
        </div>
      </form>
    </Overlay>
  );
}
