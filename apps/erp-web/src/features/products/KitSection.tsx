import { useRef, useState } from 'react';
import type { FormEvent } from 'react';
import { LoaderCircle, Pencil, Plus, Trash2 } from 'lucide-react';
import { useWorkspace } from '../../app/workspace';
import { Empty, Table } from '../../components';
import { LookupPicker } from '../../components/LookupPicker';
import { request } from '../../lib/api';
import type { Row } from '../../lib/api';
import { fmt, num, text } from '../../lib/format';
import { newRequestKey } from '../../lib/idempotency';
import { stockedItemTypes } from './itemMaster';
import type { ItemDetail } from './itemMaster';

type Line = { key: string; itemId: string; quantity: string };

const line = (itemId = '', quantity = ''): Line => ({ key: crypto.randomUUID(), itemId, quantity });

/**
 * V104 kit components: what one kit (in its base unit) is made of, and how many whole kits the components' available
 * stock makes. Planners edit the list in place: stocked items only, each once, quantities in the component's base
 * unit. Saving replaces the list (`POST /api/items/{id}/kit`); posted receipts keep what they issued.
 */
export function KitSection({ data, editable }: { data: ItemDetail; editable: boolean }) {
  const workspace = useWorkspace();
  const { refresh, notify } = workspace;
  const item = data.item;
  const components = data.kit || [];
  const [lines, setLines] = useState<Line[] | null>(null);
  const [error, setError] = useState('');
  const [saving, setSaving] = useState(false);
  const requestKey = useRef('');

  function startEditing() {
    requestKey.current = newRequestKey();
    setError('');
    setLines(
      components.length
        ? components.map((c) => line(text(c.component_item_id), text(num(c.quantity))))
        : [line()],
    );
  }

  async function save(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    if (!lines || saving) return;
    const chosen = lines.filter((l) => l.itemId || l.quantity);
    if (chosen.some((l) => !l.itemId || !(Number(l.quantity) > 0))) {
      setError('Choose an item and a quantity above zero on every line, or remove the line.');
      return;
    }
    setSaving(true);
    setError('');
    try {
      await request(
        `/items/${item.id}/kit`,
        { components: chosen.map((l) => ({ itemId: l.itemId, quantity: l.quantity })) },
        requestKey.current,
      );
      setLines(null);
      notify(`Components of ${text(item.sku)} saved successfully.`);
      await refresh();
    } catch (problem) {
      setError((problem as Error).message);
    } finally {
      setSaving(false);
    }
  }

  const update = (key: string, patch: Partial<Line>) =>
    setLines((all) => (all || []).map((l) => (l.key === key ? { ...l, ...patch } : l)));

  return (
    <div className="drawer-section">
      <h3>
        <span>Kit components</span>
        {editable && !lines && (
          <button className="button secondary small" onClick={startEditing}>
            <Pencil size={13} />
            Edit components
          </button>
        )}
      </h3>
      {!lines && (
        <p className="muted">
          One {text(item.uom)} of this kit issues the quantities below (first expiry first) when it is sold,
          and a return puts them back.{' '}
          {data.kitAvailable != null && (
            <strong>
              {fmt(data.kitAvailable)} whole kit{num(data.kitAvailable) === 1 ? '' : 's'} can be made from
              available stock.
            </strong>
          )}
        </p>
      )}
      {lines ? (
        <form className="kit-editor" onSubmit={save} aria-label={`Components of ${text(item.sku)}`}>
          {lines.map((l, index) => (
            <div className="kit-line" key={l.key}>
              <div className="field">
                <span>Component {index + 1}</span>
                <LookupPicker
                  kind="items"
                  label={`Component ${index + 1}`}
                  value={l.itemId}
                  onChange={(id) => update(l.key, { itemId: id })}
                  filter={{ type: stockedItemTypes, active: true }}
                  exclude={(row) =>
                    row.id === item.id || lines.some((o) => o.key !== l.key && o.itemId === row.id)
                  }
                  noun="stocked items"
                  known={components.map((c) => ({ ...c, id: text(c.component_item_id) }) as Row)}
                  required
                />
              </div>
              <label className="field">
                <span>Quantity per kit</span>
                <input
                  type="number"
                  min="0.000001"
                  step="0.000001"
                  inputMode="decimal"
                  value={l.quantity}
                  aria-label={`Quantity of component ${index + 1}`}
                  onChange={(e) => update(l.key, { quantity: e.target.value })}
                />
              </label>
              <button
                type="button"
                className="icon-button"
                aria-label={`Remove component ${index + 1}`}
                onClick={() => setLines((all) => (all || []).filter((o) => o.key !== l.key))}
              >
                <Trash2 size={15} />
              </button>
            </div>
          ))}
          {error && (
            <p className="form-error" role="alert">
              {error}
            </p>
          )}
          <div className="kit-actions">
            <button
              type="button"
              className="button secondary small"
              disabled={lines.length >= 30}
              onClick={() => setLines([...(lines || []), line()])}
            >
              <Plus size={13} />
              Add component
            </button>
            <span className="grow" />
            <button
              type="button"
              className="button secondary small"
              onClick={() => setLines(null)}
              disabled={saving}
            >
              Cancel
            </button>
            <button type="submit" className="button primary small" disabled={saving}>
              {saving && <LoaderCircle className="spin" size={13} />}
              Save components
            </button>
          </div>
        </form>
      ) : components.length ? (
        <Table
          compact
          pageSize={50}
          rows={components.map((c) => ({ ...c, id: text(c.component_item_id) }))}
          columns={[
            {
              label: 'Component',
              render: (r) => (
                <div className="cell-stack">
                  <strong>{text(r.name)}</strong>
                  <span>{text(r.sku)}</span>
                </div>
              ),
            },
            { label: 'Per kit', render: (r) => `${fmt(r.quantity, 6)} ${text(r.uom)}` },
            { label: 'Available', render: (r) => `${fmt(r.available, 3)} ${text(r.uom)}` },
            {
              label: 'Kits',
              render: (r) => fmt(Math.max(0, Math.floor(num(r.available) / Math.max(num(r.quantity), 1e-9)))),
            },
          ]}
        />
      ) : (
        <Empty
          title="No components yet"
          body={
            editable
              ? 'Add the stocked items one kit contains; the till cannot sell the kit until it has components.'
              : 'A planner adds the stocked items one kit contains.'
          }
        />
      )}
    </div>
  );
}
